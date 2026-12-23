package com.dhhxfggg.pjm.domain.ai

import androidx.compose.runtime.Immutable
import com.dhhxfggg.pjm.domain.util.UiText

/**
 * AI 能力探测：哪些任务本机可以做。
 *
 * 抽象出来而不是直接依赖某个厂商 SDK，是为了让「厂商模型换了」只影响注册表，
 * 不影响任何调用方。
 */
enum class AiTask {
    /** 为文件起一个可读的名字（替代 UUID / 哈希这类机器名） */
    SUGGEST_NAME,

    /** 摘要：长文、章节、笔记 */
    SUMMARIZE,

    /** 改写：润色、纠错、换语气 */
    REWRITE,

    /** 图片描述：给无标题的图片生成可读描述 */
    DESCRIBE_IMAGE,

    /** 翻译 */
    TRANSLATE,

    /** 自由问答 */
    QA,
}

/**
 * 一条对话消息（多轮历史里的一项）。
 *
 * 聊天场景必须保留角色：把「用户问 / 模型答」压成一段纯文本，
 * 模型就分不清哪句是自己的话，续写时容易自问自答。
 *
 * @property role 角色：system / user / assistant / tool
 * @property content 正文
 * @property toolCallId 当 role 为 tool 时，对应那次工具调用的标识
 * @property toolName 当 role 为 tool 时，是哪个工具产出的。
 *   装配请求时要靠它给合成的 assistant 消息填 tool_calls 的 function 名 ——
 *   名字对不上会被网关判成无效请求。
 */
data class AiMessage(
    val role: String,
    val content: String,
    val toolCallId: String? = null,
    val toolName: String? = null,
    /**
     * 这一条 assistant 消息产出的推理过程（`reasoning_content`）。
     *
     * ### 为什么必须留着，而不是只给界面折叠用
     * 带 `tools` 的请求里，DeepSeek 的思考模式要求**把每一轮 assistant 的
     * `reasoning_content` 原样回传**，否则直接 400：
     * 「The `reasoning_content` in the thinking mode must be passed back to the API」。
     *
     * 官方文档 [Thinking Mode / Tool Calls](https://api-docs.deepseek.com/guides/thinking_mode/)
     * 写得很明确：请求带 `tools` 时，**所有后续请求**都要完整回传，
     * 包括「这一轮根本没调工具」的那些助手消息。不带 `tools` 时则不需要，传了也会被忽略。
     *
     * 所以它跟 [content] 一样是**协议字段**，不是展示用的附带信息：
     * 装配请求时（`buildMessages`）在带工具的请求里必须回填。
     */
    val reasoning: String? = null,
    /**
     * 随这条消息一同发给模型的图片（工具看图时填入）。
     *
     * 与 [com.dhhxfggg.pjm.domain.ai.AiRequest.inputImage] 的区别：
     * 后者是**用户本轮**的图，只在第一轮发；这里是**工具本轮取回**的图，
     * 作为一条独立的多模态消息在工具结果之后回喂，本轮有效、不落库。
     * 默认空，不影响现有消息。
     */
    val images: List<ToolImage> = emptyList(),
    /**
     * 这条消息引用的**服务端文件 id**（先上传解析、再在请求里引用）。
     *
     * ### 为什么每一轮都要带上
     * 支持文件直传的服务只认 `file_id`，请求里不能放文件内容。
     * 历史消息若不带引用，模型从第二轮起就看不到那份文档 ——
     * 表现是「第一轮答得好好的，追问就开始瞎编」。
     */
    val fileIds: List<String> = emptyList(),
) {
    /**
     * 是不是「工具结果」消息。
     *
     * 工具结果必须用**原生**的 role=tool 回喂，不能降级成 user 文本 ——
     * 降级后，工具输出和用户的话在模型眼里就没有区别，
     * 用户文件里的恶意内容就能借这个口子注入指令。
     */
    val isToolResult: Boolean get() = role == "tool"
}

/**
 * 一次 AI 调用请求。
 *
 * 输入用不可变数据类承载，不引用任何 UI 或领域实体：
 * 调用方负责把领域对象（文件、章节）转成请求，提供方只认得请求。
 *
 * @property task 任务类型
 * @property prompt 指令文本（作为 system 消息）
 * @property history 多轮历史，按时间顺序追加在 [inputText] 之前
 * @property inputText 文本输入（正文、章节内容）；聊天场景历史里已含本轮提问时留空
 * @property inputImage 图片输入的原始字节
 * @property inputMimeType 图片输入的 MIME 类型
 * @property maxOutputChars 输出长度上限，防止一次调用产出超长文本占满内存
 */
data class AiRequest(
    val task: AiTask,
    val prompt: String,
    val history: List<AiMessage> = emptyList(),
    val inputText: String? = null,
    val inputImage: ByteArray? = null,
    val inputMimeType: String? = null,
    /**
     * 本轮**额外的**图片输入（聊天附件里的多张图、PDF 渲染页）。
     *
     * ### 为什么与 [inputImage] 并存
     * [inputImage] 是「那一张」的历史协议位，已有调用点（阅读器、工具回喂）
     * 都在用它；多图是后加的。装配请求时两者会被**合并成同一条**多模态消息
     * （见 `RemoteAiProvider.buildMessages`），所以对模型而言没有区别 ——
     * 拆成两条会让模型以为用户分两次发了图。
     */
    val inputImages: List<ToolImage> = emptyList(),
    val maxOutputChars: Int = 4096,
) {
    // data class 的 equals/hashCode 对 ByteArray 按引用比较，
    // 会让「内容相同的两张图」判为不等。显式按内容比较。
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AiRequest) return false
        return task == other.task &&
            prompt == other.prompt &&
            history == other.history &&
            inputText == other.inputText &&
            inputMimeType == other.inputMimeType &&
            maxOutputChars == other.maxOutputChars &&
            inputImages == other.inputImages &&
            (inputImage?.contentEquals(other.inputImage) ?: (other.inputImage == null))
    }

    override fun hashCode(): Int {
        var result = task.hashCode()
        result = 31 * result + prompt.hashCode()
        result = 31 * result + history.hashCode()
        result = 31 * result + (inputText?.hashCode() ?: 0)
        result = 31 * result + (inputMimeType?.hashCode() ?: 0)
        result = 31 * result + maxOutputChars
        result = 31 * result + inputImages.hashCode()
        result = 31 * result + (inputImage?.contentHashCode() ?: 0)
        return result
    }

    /** 这条请求是否携带图片（本轮输入图，或历史里工具取回的图） */
    val hasImages: Boolean
        get() = inputImage?.isNotEmpty() == true || inputImages.isNotEmpty() || history.any { it.images.isNotEmpty() }

    /**
     * 去掉所有图片、并追加一段说明后的请求。
     *
     * 模型/网关不支持视觉时用它重试：让模型基于文字正常回答，
     * 并按 [visionNotice] 如实告诉用户它看不到图，不编造图片内容。
     *
     * ### [inputImages] 也必须清掉
     * 聊天附件走的是这个字段。只清 [inputImage] 的话，降级重试会把
     * **同一批图**原样再发一遍，几乎必然再次失败 —— 而界面还会说
     * 「已去掉图片重试」。两个图片通道必须一起清，否则「降级」是空操作。
     */
    fun withoutImages(visionNotice: String): AiRequest =
        copy(
            prompt = "$prompt\n\n$visionNotice",
            inputImage = null,
            inputMimeType = null,
            inputImages = emptyList(),
            history = history.map { if (it.images.isEmpty()) it else it.copy(images = emptyList()) },
        )
}

/**
 * 一次调用消耗的 token 数量。
 *
 * ### 为什么值得单独建模
 * token 是**钱**。用户在一个多轮 + 工具调用的会话里无法判断「这一问一共花了多少」——
 * 一次排查可能连调 9 次工具，每次请求都把整段历史重新发一遍，
 * 账单涨在用户看不见的地方。
 *
 * 各字段都来自服务端的 `usage`，**不做估算**：
 * 估算出来的数字比没有更糟（用户会拿它当真）。服务端没给就是 null。
 *
 * @property promptTokens 输入总量（**含**缓存命中部分）
 * @property completionTokens 输出（正文 + 推理 + 工具提议）
 * @property reasoningTokens 输出里的思考部分（各家口径不同，能拿到就有）
 * @property cachedTokens 输入里**命中缓存**的部分，是 [promptTokens] 的子集。
 *   0 表示「没命中」或「服务端不报」——这两件事在协议上无法区分，
 *   所以 0 一律按「没有可展示的缓存信息」处理，不显示。
 *   它是**省钱的关键指标**：命中部分通常按 1/10 even 更低计价。
 */
@Immutable
data class AiTokenUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val cachedTokens: Int = 0,
) {
    /** 总消耗 */
    val totalTokens: Int get() = promptTokens + completionTokens

    /** 有没有真拿到数（全 0 视为服务端没给，界面据此不显示） */
    val hasData: Boolean get() = promptTokens > 0 || completionTokens > 0

    /** 有没有可展示的缓存命中数 */
    val hasCache: Boolean get() = cachedTokens > 0

    /** 缓存命中率（0f～1f）；没有输入时为 0 */
    val cacheHitRate: Float
        get() = if (promptTokens > 0) cachedTokens.toFloat() / promptTokens else 0f

    /** 合并两次调用的用量（多步工具调用会累加） */
    operator fun plus(other: AiTokenUsage): AiTokenUsage =
        AiTokenUsage(
            promptTokens = promptTokens + other.promptTokens,
            completionTokens = completionTokens + other.completionTokens,
            reasoningTokens = reasoningTokens + other.reasoningTokens,
            cachedTokens = cachedTokens + other.cachedTokens,
        )

    companion object {
        /** 服务端没给用量时的占位（[hasData] 为 false） */
        val NONE = AiTokenUsage()
    }
}

/**
 * 一次 AI 调用的结果。
 *
 * 三种结局必须分开：**不可用**不是**失败**。
 * 前者表示「这台设备/这个版本没有 AI」，后者表示「有 AI 但这次没成」——
 * 界面上的处理完全不同（前者隐藏入口，后者提示重试）。
 */
sealed class AiResult {
    /**
     * 成功。
     *
     * @property text 模型这一轮输出的正文
     * @property toolCalls 模型提出的工具调用（**只是提议**，是否执行由闸门裁决）
     * @property reasoning 模型的推理过程（如果有），单独带出来，不与正文混在一起
     * @property usage 这一轮的 token 用量；服务端没给时为 [AiTokenUsage.NONE]
     * @property truncated 这次回答**被截断**：流在中途断了，[text] 只是收到的那一半。
     *   有内容 ≠ 完整回答 —— 不把两者分开，历史里就会留下一条看起来正常、
     *   其实停在半句话的回答，而工具提议还可能带着半截参数。
     */
    data class Success(
        val text: String,
        val providerId: String? = null,
        val toolCalls: List<AiToolCall> = emptyList(),
        val reasoning: String? = null,
        val usage: AiTokenUsage = AiTokenUsage.NONE,
        val truncated: Boolean = false,
    ) : AiResult()

    /**
     * 没有可用的提供方：调用方应当隐藏 AI 相关入口，而不是报错。
     *
     * [reason] 是可延迟本地化的文本：宿主原因指向字符串资源，插件/外部原因原样透传。
     */
    data class Unavailable(
        val reason: UiText,
    ) : AiResult()

    /** 有提供方但这次没成（网络、超时、内容审核等）；[message] 同样不提前固化语言 */
    data class Failed(
        val message: UiText,
        val cause: Throwable? = null,
    ) : AiResult()
}

/**
 * AI 调用入口。
 *
 * 这是应用内**唯一**允许调用 AI 的地方。界面与领域层只依赖本接口，
 * 不直接依赖任何厂商 SDK：将来接入端侧模型（Android 原生 AI）或远端服务，
 * 都只新增一个 [AiProvider] 实现并注册，调用方一行不改。
 *
 * 实现必须是**可用性安全**的：设备不支持、没有模型、没装 Play 服务时，
 * 一律返回 [AiResult.Unavailable] 或 [AiCapabilities] 的不可用状态，
 * 绝不抛异常打断业务流程。
 */
interface AiEngine {
    /**
     * 当前能力快照。
     *
     * 实现可以缓存结果，但必须在提供方注册/失效时能刷新，
     * 否则「注册了提供方却仍然显示不可用」会成为难以排查的问题。
     */
    suspend fun capabilities(): AiCapabilities

    /**
     * 执行一次调用。
     *
     * 永不抛异常：所有失败都以 [AiResult.Failed] 返回。
     */
    suspend fun generate(request: AiRequest): AiResult
}
