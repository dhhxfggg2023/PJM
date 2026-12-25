package com.dhhxfggg.pjm.domain.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 把「已确认密码的入库重试请求」按顺序投递到执行器，遇到目标占位未释放时等待而不是丢弃。
 *
 * 为什么需要它：批量加密包连续弹密码框时，用户可能在上一笔重试还没结束时就把下一笔密码也输完了。
 * 若立刻启动 Service，`CabinetService.tryBeginOperation(TASK_STORE)` 会失败并丢弃请求，而队列里该文件已出队。
 *
 * 防丢三条铁律：
 * 1. 确认占位空闲后才把条目从 `queue` 移除 —— 协程在等待期间被取消时条目仍在队列中；
 * 2. 投递一项后轮询等待占位真正变为「占用中」（而非固定 sleep 碰运气）再投递下一项，避免 Service 冷启动慢导致撞车；
 * 3. drain 协程异常退出（非取消）且队列仍非空时立即自愈重启；被取消时不原地复活，队列保留，由下一次 `enqueue` 续跑。
 *
 * 纯 Kotlin 实现，不依赖 Android 类型，方便纯 JVM 单测验证并发投递与等待语义。
 */
internal class RetryLaunchGate<T>(
    private val onLaunch: (T) -> Unit,
    private val pollIntervalMs: Long = POLL_INTERVAL_MS,
    private val claimTimeoutMs: Long = CLAIM_TIMEOUT_MS,
) {
    private val queue = ArrayDeque<T>()
    private val lock = Any()
    private var activeJob: Job? = null
    private var isBusyCheck: (() -> Boolean)? = null
    private var scopeRef: CoroutineScope? = null

    val pendingCount: Int get() = synchronized(lock) { queue.size }

    /** 把一项请求交给 drain 协程按顺序投递；不会丢失或覆盖同一位置 */
    fun enqueue(
        scope: CoroutineScope,
        item: T,
        isSlotBusy: () -> Boolean,
    ): Job =
        synchronized(lock) {
            queue.addLast(item)
            scopeRef = scope
            isBusyCheck = isSlotBusy
            startDrainLocked()
        }

    /** 必须在持有 [lock] 时调用 */
    private fun startDrainLocked(): Job {
        // 只有「还没有 drain 协程」或「上一个已真正结束」时才启动新的。
        activeJob?.let { if (it.isActive) return it }
        val scope = scopeRef ?: error("RetryLaunchGate 尚未通过 enqueue 提供作用域")
        val busyCheck = isBusyCheck ?: error("RetryLaunchGate 尚未通过 enqueue 提供占位检查")
        var crashed = false
        val job =
            scope.launch {
                try {
                    drain(busyCheck)
                } catch (c: CancellationException) {
                    // 取消（无论取消 scope 还是单独取消返回的 Job）都视为调用方主动叫停投递：
                    // 队列保留在 lock 内，绝不原地复活，留给下一次 enqueue 用新协程续跑。
                    throw c
                } catch (t: Throwable) {
                    crashed = true
                    throw t
                } finally {
                    val me = currentCoroutineContext()[Job]
                    val restart =
                        synchronized(lock) {
                            // 只清理自己的句柄：旧 job 退出时不能把已经接管的新 job 句柄抹掉
                            if (activeJob === me) activeJob = null
                            crashed && queue.isNotEmpty() && scope.isActive
                        }
                    if (restart) runCatching { synchronized(lock) { startDrainLocked() } }
                }
            }
        activeJob = job
        return job
    }

    private suspend fun drain(busyCheck: () -> Boolean) {
        while (true) {
            currentCoroutineContext().ensureActive()
            // 只有占位空闲且能成功出队时才投递；忙时保留队首在队列中，取消也不丢
            val next = synchronized(lock) { if (queue.isNotEmpty() && !busyCheck()) queue.removeFirstOrNull() else null }
            if (next == null) {
                if (synchronized(lock) { queue.isEmpty() }) return
                delay(pollIntervalMs)
                continue
            }
            onLaunch(next)
            // 等执行器真正占住占位（Service.onStartCommand 会调 tryBeginOperation），再投递下一项
            var waited = 0L
            while (!busyCheck() && waited < claimTimeoutMs) {
                delay(pollIntervalMs)
                waited += pollIntervalMs
            }
        }
    }

    companion object {
        internal const val POLL_INTERVAL_MS = 150L
        internal const val CLAIM_TIMEOUT_MS = 5000L
    }
}
