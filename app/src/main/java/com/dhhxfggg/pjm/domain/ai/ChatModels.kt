package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 结束原因。
 *
 * 为什么不能只返回「成功/失败」：
 * 「模型正常答完了」和「AI 反复调同一个工具、我把它停了」对用户是两件事。
 * 后者必须让用户知道「这不是完整答案」。
 */
enum class AiEndReason {
    /** 正常完成 */
    COMPLETED,

    /** 工具轮次用尽，被强制收尾 */
    MAX_STEPS,

    /**
     * 只产出了推理过程、没有正文。
     *
     * 推理模型的思考与正文共用 `max_tokens`：额度不够时它会想完就把额度用光，
     * 正文一个字都没输出。这不是失败（服务端回了 200），但也不是完整答案 ——
     * 界面必须明确说「只想到一半」，并给出重试/调低思考强度的出路。
     */
    REASONING_ONLY,

    /**
     * 流在中途断了，收到的内容只是半截回答。
     *
     * 与 [ERROR] 分开：这里**有**内容，所以不能报错；但也不是完整答案，
     * 历史里必须留下痕迹（见 [TRUNCATED_STREAM_MARK]），否则重开会话时
     * 一条停在半句话的回答看起来和正常回答一模一样。
     */
    TRUNCATED,

    /** 出错 */
    ERROR,

    /** 用户取消 */
    CANCELLED,
}

/**
 * 流被中断时的正文标记。
 *
 * 写进落库的正文而不是只做界面提示：界面状态一关页面就没了，
 * 而「这条回答不完整」是这条消息的**属性**，必须跟着它。
 * 代价是这行字会随历史回喂给模型 —— 那反而不是坏事：
 * 模型自己也能看到这段回答没说完，不会接着当成已经说完的结论。
 */
internal const val TRUNCATED_STREAM_MARK = "\n\n…（回答在这里被网络中断，以上可能不完整）"

/**
 * 模型只产出思考过程、没有正文时落库的规范占位符。
 *
 * 这是**落库文本**（也会回喂模型），契约是不可变的规范串；界面按当前语言显示本地化文案时，
 * 用 [StoredAnswerText.localized] 在渲染层替换，不改变历史记录与模型看到的文本。
 * 放在 [ChatModels] 而不是 `ChatAnswerStore` 的私有常量里，是为了让界面层能按规范串做精确匹配。
 */
internal const val NO_ANSWER_PLACEHOLDER = "（模型这次只产出了思考过程，没有生成正文。可点下方重新生成，或把思考强度调低。）"

/**
 * 给回答正文补上截断标记（只有 [AiEndReason.TRUNCATED] 才补）。
 *
 * 单独成形是为了能被单测钉住：这个标记决定「历史里那条回答看起来完不完整」，
 * 而它藏在落库路径中间，没法在 JVM 里跑完整条链路。
 */
internal fun withTruncationMark(
    text: String,
    endReason: AiEndReason,
): String = if (endReason == AiEndReason.TRUNCATED) text + TRUNCATED_STREAM_MARK else text

/**
 * 落库回答正文的**显示层**本地化映射（纯函数，不改落库内容）。
 *
 * 落库契约：正文可能精确等于 [NO_ANSWER_PLACEHOLDER]，或以 [TRUNCATED_STREAM_MARK] 结尾。
 * 这两个规范串始终是中文，历史消息与模型回喂都依赖它们；直接改常量会让老消息失去识别，
 * 让模型看到随界面语言变化的文本。所以只在渲染层替换成当前语言的资源串：
 *  - 精确等于规范占位符 → 本地化占位符；
 *  - 以规范截断标记结尾 → 保留正文前缀，把结尾标记换成本地化标记；
 *  - 其他内容（包括只是相似、但并不精确/结尾匹配的文本）原样返回，避免误改正常回答。
 *
 * @param content 落库正文（数据库里的原文）
 * @param placeholder 当前语言的占位符资源串（中文下与 [NO_ANSWER_PLACEHOLDER] 逐字一致）
 * @param truncatedMark 当前语言的截断标记资源串（中文下与 [TRUNCATED_STREAM_MARK] 逐字一致）
 */
object StoredAnswerText {
    fun localized(
        content: String,
        placeholder: String,
        truncatedMark: String,
    ): String =
        when {
            content == NO_ANSWER_PLACEHOLDER -> placeholder
            content.endsWith(TRUNCATED_STREAM_MARK) -> content.removeSuffix(TRUNCATED_STREAM_MARK) + truncatedMark
            else -> content
        }
}

/**
 * 重复工具调用检测。
 *
 * 模型有时会卡在同一个调用上（「再查一条」「再列一次」），
 * 每一轮换个说法但其实在做同一件事。
 *
 * 命中时不**硬失败**（那只会让用户看到莫名其妙的中断），
 * 而是给模型一条提示让它换策略 —— 模型自己知道该干什么。
 */
class RepeatStreak {
    private var lastKey: String? = null
    private var count: Int = 0

    /**
     * 观察一次调用。
     *
     * @return 连续重复的次数（1 表示只是第一次，不算重复）
     */
    fun observe(call: AiToolCall): Int {
        val key = call.name + "|" + call.arguments
        if (key == lastKey) {
            count++
        } else {
            lastKey = key
            count = 1
        }
        return count
    }

    /** 是否已经到了该提醒的阈值 */
    fun shouldWarn(): Boolean = count >= WARN_THRESHOLD

    /** 给模型的提醒文案 */
    fun warningText(): String =
        "你已经连续 $count 次用同样的参数调用了同一个工具。" +
            "换个工具、换参数，或者直接总结你已有的信息，更可能推进这件事。"

    companion object {
        /** 提醒阈值 */
        const val WARN_THRESHOLD = 3
    }
}

/**
 * 数据库行 → 领域消息。
 *
 * 角色与内容是分开的：role 说「谁说的」，内容是正文。
 * 工具消息带 [toolName]，界面据此画成「系统回执」而不是「模型的话」。
 */
fun ChatMessageEntity.toTurn(): AiTurn {
    val segment =
        when (role) {
            ChatService.ROLE_TOOL -> AiSegment.Tool(text = content, toolName = toolName.orEmpty())
            else -> AiSegment.Text(content)
        }
    return AiTurn(role = role, segments = listOf(segment))
}

/**
 * 数据库行 → 请求里的消息。
 *
 * 工具结果用**原生**的 `role=tool`：模型能据此知道「这是工具给的，不是人说的」。
 * 降级成 user 文本会让两者无法区分 ——
 * 用户文件里的恶意内容就能借这个口子注入指令。
 *
 * ### 为什么这里要裁长度
 *
 * 用户消息与助手回答**没有任何长度上限**（工具输出有，见 `ToolOutputLimit`）。
 * 用户粘贴一段 2 MB 的日志进来时，请求体会膨胀到几 MB，
 * 服务端返回 413，而错误文案会把它说成「上下文太长，试试新建会话」——
 * 但新建会话也没用，因为用户会再粘贴同样的内容。
 *
 * 裁到 [ContextManager.MAX_MESSAGE_CHARS] 并**如实说明被裁过**，
 * 模型才知道自己看到的是节选，而不是完整内容。
 */
fun ChatMessageEntity.toMessage(
    attachmentNote: String? = null,
    /** 这条消息引用的服务端文件 id（文档直传时才有） */
    fileIds: List<String> = emptyList(),
): AiMessage {
    // 正文先裁、后拼附件说明：与 `ChatService.userContentWithAttachments`
    // 的顺序必须一致，否则「有图时本轮提问的 history 副本」认不出来，模型会收到两遍。
    val clipped = ContextManager.clip(content)
    val merged =
        if (attachmentNote.isNullOrBlank()) {
            clipped
        } else if (clipped.isBlank()) {
            attachmentNote
        } else {
            clipped + "\n\n" + attachmentNote
        }
    return AiMessage(
        role = role,
        content = merged,
        toolCallId = toolCallId,
        // 工具名要带上：装配请求时靠它给合成的 assistant tool_calls 填 function 名
        toolName = toolName,
        // 推理过程是**协议字段**：带 tools 的请求里每一轮 assistant 都要回传它，
        // 否则 DeepSeek 思考模式直接 400。界面折叠展示只是顺带的用途。
        reasoning = reasoning,
        fileIds = fileIds,
    )
}

/**
 * 数据库行 → 摘要行。
 *
 * 工具输出返回 null：摘要会作为**一条 user 消息**回喂，
 * 把工具输出混进去等于把它降级成「用户说的话」——
 * 用户文件里的恶意内容就能借这个口子注入指令。
 */
fun ChatMessageEntity.toSummaryLine(): ContextManager.SummaryLine? =
    when (role) {
        ChatService.ROLE_TOOL -> null
        ChatService.ROLE_USER -> ContextManager.SummaryLine(speaker = "用户", text = content)
        else -> ContextManager.SummaryLine(speaker = "助手", text = content)
    }

/**
 * 按图片头部的魔数判断 MIME。
 *
 * 库里只存字节、不存类型，重生成时得把它还原回去。按魔数判是唯一可靠的办法：
 * 相册里的图没有可信的扩展名，而猜错 MIME 会让服务端直接 400。
 */
fun guessImageMime(bytes: ByteArray): String =
    when {
        bytes.startsWith(0xFF, 0xD8, 0xFF) -> "image/jpeg"
        bytes.startsWith(0x89, 0x50, 0x4E, 0x47) -> "image/png"
        bytes.startsWith(0x52, 0x49, 0x46, 0x46) -> "image/webp"
        bytes.startsWith(0x47, 0x49, 0x46, 0x38) -> "image/gif"
        bytes.startsWith(0x00, 0x00, 0x00) && bytes.size > 11 && bytes[4] == 0x66.toByte() -> "image/heic"
        // 认不出来时按 jpeg：绝大多数图都能被当 jpeg 解析，
        // 而给一个空 MIME 会让服务端直接拒绝整条消息。
        else -> "image/jpeg"
    }

/** 头部是否依次等于这几个字节（越界视为不匹配） */
private fun ByteArray.startsWith(vararg prefix: Int): Boolean {
    if (size < prefix.size) return false
    return prefix.withIndex().all { (index, value) -> this[index] == value.toByte() }
}

/**
 * 把工具回执的 payload 解成「一个 JSON 对象」。
 *
 * ### 为什么要兼容两种形态
 * 工具里习惯写 `textPayload(json.toString())` —— 那是**字符串包着 JSON**，
 * 而附件落库要按字段取值（`sent` / `sent_name` / `sent_content`）。
 * 以前这里直接 `payload as? JsonObject`：字符串形态一律被判成「没有附件」，
 * 于是 `send_file_to_user` 从上线起就没真正发出过文件 ——
 * 模型收到回执以为发了，用户那边什么都收不到，日志里也没有任何异常。
 *
 * 现在两种都认：对象直接用；字符串尝试解析成对象，解析不了才当作没有附件。
 * 导出成 internal 是为了能被单测直接钉住（这条契约坏了非常安静）。
 */
internal fun sentPayloadObject(payload: JsonElement): JsonObject? =
    when (payload) {
        is JsonObject -> payload
        is JsonPrimitive -> runCatching { Json.parseToJsonElement(payload.content) as? JsonObject }.getOrNull()
        else -> null
    }
