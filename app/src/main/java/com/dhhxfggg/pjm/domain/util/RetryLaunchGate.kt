package com.dhhxfggg.pjm.domain.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 把「已确认密码的入库重试请求」按顺序投递到执行器，遇到目标占位未释放时等待而不是丢弃。
 *
 * 为什么需要它：批量加密包连续弹密码框时，用户可能在上一笔重试还没结束时就把下一笔密码也输完了。
 * 若立刻启动 Service，`CabinetService.tryBeginOperation(TASK_STORE)` 会失败并丢弃请求，而队列里该文件已出队。
 *
 * 纯 Kotlin 实现，不依赖 Android 类型，方便纯 JVM 单测验证并发投递与等待语义。
 */
internal class RetryLaunchGate<T>(
    private val onLaunch: (T) -> Unit,
) {
    private val queue = ArrayDeque<T>()
    private val lock = Any()
    private var running = false

    val pendingCount: Int get() = synchronized(lock) { queue.size }

    /** 把一项请求交给 drain 协程按顺序投递；不会丢失或覆盖同一位置 */
    fun enqueue(
        scope: CoroutineScope,
        item: T,
        isSlotBusy: () -> Boolean,
    ): Job =
        synchronized(lock) {
            queue.addLast(item)
            startDrainLocked(scope, isSlotBusy)
        }

    private fun startDrainLocked(
        scope: CoroutineScope,
        isSlotBusy: () -> Boolean,
    ): Job {
        activeJob?.let { if (it.isActive) return it }
        val job =
            scope.launch {
                try {
                    while (true) {
                        val next =
                            synchronized(lock) {
                                if (queue.isEmpty()) return@launch
                                queue.removeFirst()
                            }
                        // 投递前确认占位空闲；若已被别的入库任务占用，把条目放回队首继续等
                        while (isSlotBusy()) {
                            delay(POLL_INTERVAL_MS)
                        }
                        onLaunch(next)
                        // 给 Service.onStartCommand 留出占位时间窗，避免紧接着的下一项抢跑
                        delay(POST_LAUNCH_GRACE_MS)
                    }
                } finally {
                    synchronized(lock) {
                        activeJob = null
                        // 若协程被取消时队列里还有剩余项，由新的 scope 调 retryResume 续跑
                        running = false
                    }
                }
            }
        activeJob = job
        return job
    }

    private var activeJob: Job? = null

    companion object {
        internal const val POLL_INTERVAL_MS = 150L
        internal const val POST_LAUNCH_GRACE_MS = 250L
    }
}
