package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.isSessionGrantable
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/** 单个参数值超过这个长度就不上审批卡（多半是正文） */
private const val SHORT_VALUE_CHARS = 120

/** 审批卡摘要总长上限 */
private const val MAX_TARGET_CHARS = 200

/** 长参数在审批卡上保留的尾部字符数（主机/路径首段之外再露一段结尾） */
private const val LONG_VALUE_TAIL_CHARS = 24

/**
 * 工具审批的单一所有者：待批状态、会话校验、串行化、提议卡文案。
 *
 * 从 ChatService 抽出来之后，审批生命周期不再和请求装配、工具执行混在一个类里；
 * SessionGrants 仍由 ChatService 持有（删除会话/清空历史时要同步清理）。
 */
internal class ChatApprovalCoordinator(
    private val grants: SessionGrants,
) {
    private val _pendingApproval = MutableStateFlow<ChatService.ApprovalRequest?>(null)
    val pendingApproval: StateFlow<ChatService.ApprovalRequest?> = _pendingApproval.asStateFlow()

    /** 同一时刻只展示一个待批请求；后来者等前一个处理完，避免单槽被覆盖。 */
    private val mutex = Mutex()

    @Volatile
    private var responder: CompletableDeferred<Boolean>? = null

    @Volatile
    private var activeSessionId: String? = null

    suspend fun await(
        sessionId: String,
        tool: AiTool,
        call: AiToolCall,
    ): Boolean =
        mutex.withLock {
            val deferred = CompletableDeferred<Boolean>(currentCoroutineContext()[Job])
            val grantKey = sessionGrantKey(tool, call)
            _pendingApproval.value =
                ChatService.ApprovalRequest(
                    id = UUID.randomUUID().toString(),
                    toolName = tool.name,
                    description = describe(tool, call),
                    impact = impact(tool),
                    sessionId = sessionId,
                    canRemember = tool.actionClass.isSessionGrantable && grantKey != null,
                    grantKey = grantKey.orEmpty(),
                    highlights = highlights(tool, call),
                )
            responder = deferred
            activeSessionId = sessionId
            // deferred 以当前协程 Job 为父：外层取消会立即取消 deferred，await() 抛出 CancellationException，
            // finally 释放 mutex 并清空待批槽，后续审批不会再被孤儿请求挂住。
            try {
                deferred.await()
            } finally {
                responder = null
                activeSessionId = null
                _pendingApproval.value = null
            }
        }

    fun respond(
        approved: Boolean,
        rememberForSession: Boolean,
        sessionId: String?,
    ) {
        val request = _pendingApproval.value ?: return
        if (sessionId != null && request.sessionId != sessionId) return
        if (rememberForSession && approved && request.canRemember) {
            grants.grant(request.sessionId, request.grantKey)
        }
        responder?.complete(approved)
    }

    /**
     * 取消指定会话（或全部会话）正在挂起的审批。
     * 删除会话、清空历史或切换会话时调用，避免单槽被孤儿请求占住。
     */
    fun cancelPending(sessionId: String? = null) {
        if (sessionId != null && activeSessionId != sessionId) return
        responder?.complete(false)
        _pendingApproval.value = null
    }

    /**
     * 工具自己声明的要点清单。
     *
     * ### 为什么不让协调器去解析参数
     * 「哪些参数是权限」只有工具自己知道。让协调器按参数名猜，就会重现
     * 「按白名单取第一个参数」那种问题：猜错的时候不报错，只是卡片上少了一行。
     *
     * ### 为什么容许它抛异常
     * 工具的实现是任意的，一张卡片不值得让整轮对话陪葬。
     * 抛了就当作没有要点 —— 与「这个工具本来就没声明」同一条路径，
     * 不会把用户卡在一个永远弹不出来的批准上。
     */
    private fun highlights(
        tool: AiTool,
        call: AiToolCall,
    ): List<UiText> {
        val args = runCatching { Json.parseToJsonElement(call.arguments).jsonObject.toMap() }.getOrNull() ?: return emptyList()
        return runCatching { tool.approvalHighlightTexts(args) }
            .getOrDefault(emptyList())
            .filter { it.isNotBlank() }
    }

    /** [UiText] 是否包含可见文字（用于过滤空条目）；避免解析依赖 Context 的纯函数判断 */
    private fun UiText.isNotBlank(): Boolean =
        when (this) {
            is UiText.DynamicString -> value.isNotBlank()
            is UiText.Template -> paramList.isNotEmpty() || resId != 0
            is UiText.Concat -> parts.any { it.isNotBlank() }
            is UiText.Clamp -> inner.isNotBlank()
            is UiText.Join -> items.isNotEmpty()
            is UiText.StringResource -> true
        }

    /**
     * 审批卡的「要做什么」：动作类别基句 + 具体目标。
     *
     * 返回 [UiText]：动作基句属于界面文案（按当前语言取资源），目标摘要里的参数名/值来自工具参数，
     * 属于外部数据原样透传；两者在解析阶段才拼接，因此不提前固化语言。
     */
    fun describe(
        tool: AiTool,
        call: AiToolCall,
    ): UiText {
        val baseRes =
            when (tool.actionClass) {
                AiActionClass.READ_META, AiActionClass.READ_CONTENT -> R.string.ai_approval_base_read
                AiActionClass.SETTINGS -> R.string.ai_approval_base_settings
                AiActionClass.WRITE_CONTENT -> R.string.ai_approval_base_write
                AiActionClass.DELETE -> R.string.ai_approval_base_delete
                AiActionClass.SYSTEM -> R.string.ai_approval_base_system
                AiActionClass.SEARCH -> R.string.ai_approval_base_search
                AiActionClass.DOWNLOAD -> R.string.ai_approval_base_download
                AiActionClass.SEND_OUT -> R.string.ai_approval_base_send_out
            }
        val base = UiText.StringResource(baseRes)
        val target =
            target(call)
                ?: return UiText.Template(
                    R.string.ai_approval_with_tool,
                    UiText.Param.Nested(base),
                    UiText.Param.Literal(tool.name),
                )
        // 目标里的参数名/值原样保留（外部数据），只是嵌在本地化模板里；总长仍受 MAX_TARGET_CHARS 约束。
        return UiText.Template(
            R.string.ai_approval_with_target,
            UiText.Param.Nested(base),
            UiText.Param.Nested(UiText.Clamp(target, MAX_TARGET_CHARS)),
        )
    }

    /** 审批卡的「影响/可逆性」说明（按动作类别取资源，由界面解析） */
    fun impact(tool: AiTool): UiText =
        UiText.StringResource(
            when (tool.actionClass) {
                AiActionClass.READ_META, AiActionClass.READ_CONTENT -> R.string.ai_approval_impact_read
                AiActionClass.SETTINGS -> R.string.ai_approval_impact_settings
                AiActionClass.WRITE_CONTENT -> R.string.ai_approval_impact_write
                AiActionClass.DELETE -> R.string.ai_approval_impact_delete
                AiActionClass.SYSTEM -> R.string.ai_approval_impact_system
                AiActionClass.SEARCH -> R.string.ai_approval_impact_search
                AiActionClass.DOWNLOAD -> R.string.ai_approval_impact_download
                AiActionClass.SEND_OUT -> R.string.ai_approval_impact_send_out
            },
        )

    /**
     * 审批卡上要展示的参数摘要。
     *
     * ### 为什么不再按参数名白名单取「第一个」
     * 旧实现只认 path/name/url/query 等固定名字，取到第一个就停。于是：
     * update_setting 只显示「主题」，看不到要改成什么；delete_duplicates
     * 完全显示不出 scope（exact/similar/both）—— 用户批准的是删相似图片
     * 还是删精确重复，差别巨大，却在卡上看不见。
     *
     * 现在展示**所有短参数**（键=值），把「改什么」和「改成什么」一起摊开。
     * 长值（文件正文）仍然不上卡：审批卡只有一屏，正文既读不完也不该
     * 留在通知/截图里。
     */
    private fun target(call: AiToolCall): UiText? {
        val args =
            runCatching { Json.parseToJsonElement(call.arguments).jsonObject }
                .getOrNull() ?: return null
        // 正文类参数永远不上卡：它可能很长，也可能就是用户文件的全文。
        val bodyKeys = setOf("content", "body", "text", "data")
        val parts =
            args.entries
                .filter { (key, _) -> key !in bodyKeys }
                .mapNotNull { (key, value) ->
                    val text =
                        (value as? JsonPrimitive)
                            ?.content
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: return@mapNotNull null
                    // 长参数（URL / 检索词 / 插件输入）**不能整条消失**：以前 >120 字符直接过滤，
                    // 审批卡只剩「AI 想联网查询」，用户看不到任何目标。
                    // 现在保留主机/首段 + 省略号 + 尾部片段，让用户至少看清这次要发去哪里、带了什么。
                    if (text.length <= SHORT_VALUE_CHARS) {
                        UiText.DynamicString(key + "=" + text)
                    } else {
                        val head = text.take(SHORT_VALUE_CHARS)
                        val tail = text.takeLast(LONG_VALUE_TAIL_CHARS)
                        UiText.Concat(
                            UiText.DynamicString(key + "=" + head),
                            // 「…（共 N 字符）…」属于界面文案，按当前语言取；N 是参数长度
                            UiText.Template(R.string.ai_approval_long_value, UiText.Param.Number(text.length)),
                            UiText.DynamicString(tail),
                        )
                    }
                }
        if (parts.isEmpty()) return null
        // 多个参数按声明顺序展示；分隔符属于界面文案；超长时由调用方截断到 MAX_TARGET_CHARS。
        val sep = UiText.StringResource(R.string.ai_approval_param_separator)
        val pieces = mutableListOf<UiText>()
        parts.forEachIndexed { index, part ->
            if (index > 0) pieces += sep
            pieces += part
        }
        return UiText.Concat(*pieces.toTypedArray())
    }
}
