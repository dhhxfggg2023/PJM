package com.dhhxfggg.pjm.domain.ai.gate

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 工具批准请求：模型想做一件事，但闸门判定需要人点头。
 *
 * ### 为什么摘要由代码生成
 * [summary] 与 [toolName] 来自**闸门**，不是模型的自由文本。
 * 批准界面上的话必须可核对 —— 如果那句话是模型写的，
 * 一个被注入的模型完全可以说「读取缓存」而实际在删文件。
 * 模型负责说「想做什么」（工具名 + 参数），代码负责用固定措辞描述它。
 */
data class ToolApprovalRequest(
    /** 本次批准的唯一标识，用于把用户的决定配回等待中的调用 */
    val id: String,
    val toolName: String,
    /** 面向用户的固定措辞，如「修改设置：换壁纸」 */
    val summary: String,
    /** 工具参数原文，供用户在批准前核对具体要改什么 */
    val arguments: String,
    val actionClassLabel: String,
)

/**
 * 用户的一次决定。
 *
 * 比裸布尔多一个 [rememberAlways]：用户可以在「允许这一次」之外
 * 选择「以后这个操作都别问了」。-domain 层据此把工具名写进持久策略。
 */
data class ApprovalDecision(
    val allow: Boolean,
    val rememberAlways: Boolean = false,
)

/**
 * 批准与拒绝的通知通道。
 *
 * ### 为什么用一个进程级单例
 * 批准发生在**领域层**（[com.dhhxfggg.pjm.domain.ai.ChatService] 执行工具前），
 * 而界面在 ViewModel 层。两者之间没有天然的数据通路，
 * 且 ChatService 可能被后台任务调用（那时没有界面可以弹卡）。
 *
 * 所以走一条单向总线：
 * 1. 闸门需要批准时，领域层 `request()` 并挂起等待；
 * 2. 界面观察 [pending]，弹出提议卡；
 * 3. 用户点「允许 / 拒绝」，界面 `resolve()`；
 * 4. 领域层收到决定，继续或中止。
 *
 * ### 没有界面时的行为
 * [request] 有超时。没有界面消费（后台任务、界面被销毁）时，
 * 超时后按**拒绝**处理 —— 宁可不做，也不能在无人确认时执行写操作。
 */
object ToolApprovalBus {
    /** 等待用户决定的请求；null 表示当前没有待批准项 */
    private val _pending = MutableStateFlow<ToolApprovalRequest?>(null)
    val pending: StateFlow<ToolApprovalRequest?> = _pending.asStateFlow()

    /** 等待中的决定。一个请求对应一个 deferred，决定后立即移除 */
    private val waiters = mutableMapOf<String, CompletableDeferred<ApprovalDecision>>()

    /**
     * 请求批准并**挂起等待**用户的决定。
     *
     * @return null = 超时（按拒绝处理）；非 null = 用户的明确决定（含是否记住）
     */
    suspend fun request(
        toolName: String,
        summary: String,
        arguments: String,
        actionClassLabel: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): ApprovalDecision? {
        val id = "approval-" + java.util.UUID.randomUUID()
        val deferred = CompletableDeferred<ApprovalDecision>()
        synchronized(waiters) { waiters[id] = deferred }
        _pending.value =
            ToolApprovalRequest(
                id = id,
                toolName = toolName,
                summary = summary,
                arguments = arguments,
                actionClassLabel = actionClassLabel,
            )
        return try {
            // 超时返回 null → 按拒绝处理；明确点了「始终允许」时由领域层负责持久化
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            synchronized(waiters) { waiters.remove(id) }
            // 只清掉属于自己的那一条，避免把后来的请求误清
            if (_pending.value?.id == id) _pending.value = null
        }
    }

    /** 界面调用：用户点了「允许」「拒绝」或「始终允许」 */
    fun resolve(
        id: String,
        allow: Boolean,
        rememberAlways: Boolean = false,
    ) {
        val d = synchronized(waiters) { waiters[id] }
        d?.complete(
            ApprovalDecision(
                allow = allow,
                // 只有「允许」才允许记住；拒绝时勾了记住也不能生效
                rememberAlways = allow && rememberAlways,
            ),
        )
    }

    /** 界面销毁时放弃当前请求（按拒绝处理） */
    fun cancelPending() {
        synchronized(waiters) {
            waiters.values.forEach { it.complete(ApprovalDecision(allow = false)) }
            waiters.clear()
        }
        _pending.value = null
    }

    /**
     * 等待上限。
     *
     * 5 分钟：足够用户看到卡片并决定，又不至于让一次被遗忘的调用永远占着。
     * 超时按拒绝处理 —— 无人确认时不执行写操作。
     */
    const val DEFAULT_TIMEOUT_MS = 5 * 60 * 1000L
}
