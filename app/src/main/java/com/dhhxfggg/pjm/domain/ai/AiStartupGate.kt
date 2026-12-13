package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AI 启动闸门。
 *
 * ### 为什么需要它
 * [com.dhhxfggg.pjm.MainApplication] 的 AI provider / capability 装配原本同步跑在
 * onCreate 里，会拖首帧。现在挪到后台，但聊天、工具、语义检索都依赖「注册表已装配」；
 * 没有闸门时，用户可以在装配完成前发出一条「没有任何工具」的请求。
 *
 * ### 为什么不在测试里挂住
 * 只有 [arm] 被调用（真实 [com.dhhxfggg.pjm.MainApplication] 启动）时才等待。
 * JVM 测试通常自己构造一个已经注册好 provider 的注册表，不会 arm，因此不会等；
 * 即使测试拉起 MainApplication，ChatService 也会在注册表非空时直接跳过等待。
 *
 * ### 超时
 * 装配不应超过几秒。超时后放行并记日志：宁可让聊天报「AI 不可用」，
 * 也不能让用户点发送后永远停在「正在连接」。装配完成后再 markReady 仍有效。
 */
object AiStartupGate {
    private const val TAG = "AiStartupGate"
    private const val WAIT_TIMEOUT_MS = 10_000L

    private val armed = AtomicBoolean(false)
    private val ready = CompletableDeferred<Unit>()

    /** 真实 Application 启动时调用一次；测试不调用时闸门默认放行 */
    fun arm() {
        armed.set(true)
    }

    fun markReady() {
        ready.complete(Unit)
    }

    val isReady: Boolean get() = ready.isCompleted

    suspend fun awaitReady() {
        if (!armed.get() || ready.isCompleted) return
        val completed = withTimeoutOrNull(WAIT_TIMEOUT_MS) { ready.await() }
        if (completed == null) {
            PjmLogger.w(TAG, "AI 启动装配超时，放行请求（能力可能不完整）")
        }
    }
}
