package com.dhhxfggg.pjm.domain.service

import com.dhhxfggg.pjm.domain.util.OperationQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 批量入库/加密的排队与 Job 生命周期调度器（纯 Kotlin，无 Android 依赖）。
 *
 * 约束：所有公开方法与内部收尾都在主线程串行执行（调用方从主线程 submit，完成回调经 postMain 回主线程）。
 * - 同一 taskId 单飞 FIFO：前一个没跑完后续只排队，绝不调用 onIdle 停服；
 * - 不同 taskId（store / encrypt）各自独立追踪 Job，先完成的不会把后完成的停掉；
 * - 只有全部 Job 完成且所有待执行队列都清空时才回调 onIdle（由宿主调 stopSelf(最新 startId)）；
 * - 占位被外部临时占用时条目留在队列里，由轻量轮询重试唤醒，不出队丢弃。
 */
internal class CabinetTaskScheduler(
    private val scope: CoroutineScope,
    private val tryBeginOperation: (String) -> Boolean,
    private val endOperation: (String) -> Unit,
    private val clearProgress: (String) -> Unit,
    private val onIdle: (Int) -> Unit,
    private val postMain: (() -> Unit) -> Unit,
    private val slotRetryDelayMs: Long = DEFAULT_SLOT_RETRY_DELAY_MS,
) {
    private val pendingQueue = OperationQueue()
    private val activeJobs = mutableSetOf<Job>()
    private val runningTaskIds = mutableSetOf<String>()
    private val retryScheduled = mutableSetOf<String>()
    private var lastStartId = 0
    private var pendingItemCount = 0

    fun submit(
        taskId: String,
        startId: Int,
        body: suspend () -> Unit,
    ) {
        if (!scope.isActive) return
        lastStartId = startId
        pendingItemCount++
        pendingQueue.enqueue(taskId) { startJobNow(taskId, body) }
        drain(taskId)
    }

    private fun drain(taskId: String) {
        if (!scope.isActive || taskId in runningTaskIds || pendingItemCount == 0) return
        if (!tryBeginOperation(taskId)) {
            scheduleSlotRetry(taskId)
            return
        }
        val next = pendingQueue.takeNextIfAny(taskId)
        if (next == null) {
            endOperation(taskId)
            return
        }
        pendingItemCount--
        next.invoke()
    }

    private fun scheduleSlotRetry(taskId: String) {
        if (taskId in retryScheduled || !scope.isActive) return
        retryScheduled += taskId
        scope.launch {
            delay(slotRetryDelayMs)
            postMain {
                retryScheduled.remove(taskId)
                drain(taskId)
            }
        }
    }

    private fun startJobNow(
        taskId: String,
        body: suspend () -> Unit,
    ) {
        val job = scope.launch(start = CoroutineStart.LAZY) { body() }
        activeJobs += job
        runningTaskIds += taskId
        job.invokeOnCompletion {
            postMain {
                // 先移除旧 Job 并释放旧任务的占位/取消绑定，再启动下一个任务，
                // 避免清理动作落到新任务刚注册的 runningJobs 上。
                activeJobs.remove(job)
                runningTaskIds.remove(taskId)
                clearProgress(taskId)
                endOperation(taskId)
                if (scope.isActive) {
                    drain(taskId)
                    if (activeJobs.isEmpty() && pendingItemCount == 0) {
                        onIdle(lastStartId)
                    }
                }
            }
        }
        job.start()
    }

    companion object {
        internal const val DEFAULT_SLOT_RETRY_DELAY_MS: Long = 200L
    }
}
