package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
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
        if (rememberForSession && approved) {
            grants.grant(request.sessionId, request.toolName)
        }
        responder?.complete(approved)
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
                AiActionClass.SYSTEM -> "AI 想执行一项系统级操作"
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
            AiActionClass.SYSTEM -> "可能影响系统状态"
            AiActionClass.SEARCH -> "检索词会发到第三方"
            AiActionClass.DOWNLOAD -> "地址会发给对方，文件会占用手机存储"
            AiActionClass.SEND_OUT -> "内容会离开本机"
        }

    /** 路径/地址/关键词可以给用户看；正文不在审批卡上展示。 */
    private fun target(call: AiToolCall): String? {
        val args =
            runCatching { Json.parseToJsonElement(call.arguments).jsonObject }
                .getOrNull() ?: return null
        val key =
            listOf("path", "relativePath", "name", "url", "query", "title", "key")
                .firstOrNull { candidate -> (args[candidate] as? JsonPrimitive)?.content?.isNotBlank() == true }
                ?: return null
        val raw = (args[key] as? JsonPrimitive)?.content?.trim() ?: return null
        return raw.take(120).ifBlank { null }
    }
}
