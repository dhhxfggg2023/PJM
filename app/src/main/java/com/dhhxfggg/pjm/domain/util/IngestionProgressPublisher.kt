package com.dhhxfggg.pjm.domain.util

/**
 * 入库链路的进度发布器：把 [IngestionProgress] 的阶段快照节流后同步到顶部横幅与调用方回调。
 *
 * - 每次横幅更新都带齐阶段边界（stages），同一 taskId 不会沿用旧任务残留的分段；
 * - 状态文案 150ms 内合并刷新（含不同文件名的条目文案），避免高条目数包上万次刷新 StateFlow；
 * - 快照与写入在同一把锁内完成，并发协程不会用旧进度覆盖新进度。
 */
internal class IngestionProgressPublisher(
    private val progress: IngestionProgress,
    private val storingLabel: String,
    private val onStatus: (String) -> Unit,
    private val onProgress: (Float) -> Unit,
    private val taskId: String = CabinetTasks.TASK_STORE,
) {
    private val throttle = ProgressThrottle()
    private val statusLock = Any()
    private val publishLock = Any()
    private var lastStatus = ""
    private var lastStatusAt = 0L

    /** 任务起步：立即把带阶段边界的初始横幅显示出来。 */
    fun start() {
        val snap = progress.snapshot()
        CabinetManager.updateProgress(snap.progress, storingLabel, taskId = taskId, stages = snap.stages)
    }

    fun currentMessage(): String = synchronized(statusLock) { lastStatus.ifEmpty { storingLabel } }

    /** 更新阶段文案：非关键状态 150ms 内合并；最终文案由 [IngestionStatus.reportFinal] 直接下发，不走这里。 */
    fun status(message: String) {
        val now = System.currentTimeMillis()
        synchronized(statusLock) {
            if (now - lastStatusAt < 150L && lastStatus.isNotEmpty()) return
            lastStatus = message
            lastStatusAt = now
        }
        onStatus(message)
        synchronized(publishLock) {
            emit(progress.snapshot(), message)
        }
    }

    fun prepareBytes(delta: Long) {
        if (delta <= 0) return
        progress.onPrepareBytes(delta)
        publish()
    }

    fun processBytes(delta: Long) {
        if (delta <= 0) return
        progress.onProcessBytes(delta)
        publish()
    }

    /** 一个工作单元的解压/解密/写入真正完成（尚未写库）。 */
    fun unitProcessed() {
        progress.onUnitPrepared()
        progress.onUnitProcessed()
        publish(force = true)
    }

    /** 一个工作单元已写库或确定失败。 */
    fun unitSettled() {
        progress.onUnitSettled()
        publish(force = true)
    }

    /** 未进入处理就结束的单元（重复/跳过/等待密码/失败/空包）：一次性走完三个阶段。 */
    fun unitFinished() {
        progress.onUnitPrepared()
        progress.onUnitProcessed()
        progress.onUnitSettled()
        publish(force = true)
    }

    /** 收尾动作自身完成度（0=开始刷新索引，1=刷新返回，尚未到 100%）。 */
    fun finalizing(local: Float) {
        progress.onFinalizing(local)
        publish(force = true)
    }

    private fun publish(force: Boolean = false) {
        synchronized(publishLock) {
            val snap = progress.snapshot()
            val allowed = throttle.shouldReport(snap.progress, System.currentTimeMillis())
            if (!force && !allowed) return
            emit(snap, currentMessage())
        }
    }

    private fun emit(
        snap: IngestionProgress.Snapshot,
        message: String,
    ) {
        onProgress(snap.progress)
        CabinetManager.updateProgress(snap.progress, message, taskId = taskId, stages = snap.stages)
    }

    /**
     * 进度回调的节流器（跨过 1% 或距上次超过 500ms 才放行）。
     *
     * 「读游标 → 判断 → 写游标」必须是一个原子步骤：入库是并发多路（MAX_PARALLEL_TASKS 2~4 路），
     * 多条流会同时上报；用两个普通 var 先读后写的话，两个协程都可能通过节流判定（#58）。
     */
    private class ProgressThrottle {
        private val lock = Any()
        private var lastProgress = -1f
        private var lastTime = 0L

        fun shouldReport(
            progress: Float,
            now: Long,
        ): Boolean =
            synchronized(lock) {
                val allowed = (progress - lastProgress >= 0.01f) || (now - lastTime > 500)
                if (allowed) {
                    lastProgress = progress
                    lastTime = now
                }
                allowed
            }
    }
}
