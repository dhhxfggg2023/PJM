package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.isSessionGrantable
import kotlinx.coroutines.CompletableDeferred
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

    suspend fun await(
        sessionId: String,
        tool: AiTool,
        call: AiToolCall,
    ): Boolean =
        mutex.withLock {
            val deferred = CompletableDeferred<Boolean>()
            _pendingApproval.value =
                ChatService.ApprovalRequest(
                    id = UUID.randomUUID().toString(),
                    toolName = tool.name,
                    description = describe(tool, call),
                    impact = impact(tool),
                    sessionId = sessionId,
                    canRemember = tool.actionClass.isSessionGrantable,
                    grantKey = sessionGrantKey(tool, call),
                    highlights = highlights(tool, call),
                )
            responder = deferred
            try {
                deferred.await()
            } finally {
                responder = null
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
    ): List<String> {
        val args = runCatching { Json.parseToJsonElement(call.arguments).jsonObject.toMap() }.getOrNull() ?: return emptyList()
        return runCatching { tool.approvalHighlights(args) }
            .getOrDefault(emptyList())
            .filter { it.isNotBlank() }
    }

    fun describe(
        tool: AiTool,
        call: AiToolCall,
    ): String {
        val base =
            when (tool.actionClass) {
                AiActionClass.READ_META, AiActionClass.READ_CONTENT -> "AI 想读取文件"
                AiActionClass.SETTINGS -> "AI 想修改一项设置"
                AiActionClass.WRITE_CONTENT -> "AI 想改动你的数据"
                AiActionClass.DELETE -> "AI 想删除文件"
                AiActionClass.SYSTEM -> "AI 想安装一个新能力"
                AiActionClass.SEARCH -> "AI 想联网查询"
                AiActionClass.DOWNLOAD -> "AI 想从网上下载文件"
                AiActionClass.SEND_OUT -> "AI 想把内容发送到本机之外"
            }
        val target = target(call) ?: return "$base（${tool.name}）"
        return "$base：$target"
    }

    fun impact(tool: AiTool): String =
        when (tool.actionClass) {
            AiActionClass.READ_META, AiActionClass.READ_CONTENT -> "只是读取，不会改动任何东西"
            AiActionClass.SETTINGS -> "改错了可以再改回来"
            AiActionClass.WRITE_CONTENT -> "改动通常可以撤销，但要看具体操作"
            AiActionClass.DELETE -> "删除后无法恢复"
            AiActionClass.SYSTEM -> "装上之后它能按上面列出的范围联网，直到你卸载它"
            AiActionClass.SEARCH -> "检索词会发到第三方"
            AiActionClass.DOWNLOAD -> "地址会发给对方，文件会占用手机存储"
            AiActionClass.SEND_OUT -> "内容会离开本机"
        }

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
    private fun target(call: AiToolCall): String? {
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
                    val shown =
                        if (text.length <= SHORT_VALUE_CHARS) {
                            text
                        } else {
                            val head = text.take(SHORT_VALUE_CHARS)
                            val tail = text.takeLast(LONG_VALUE_TAIL_CHARS)
                            head + "…（共" + text.length + "字符）…" + tail
                        }
                    key to shown
                }.map { (key, value) -> key + "=" + value }
        if (parts.isEmpty()) return null
        // 多个参数按声明顺序展示；超长时截断，不把整串塞进卡片。
        return parts.joinToString("、").take(MAX_TARGET_CHARS).ifBlank { null }
    }
}
