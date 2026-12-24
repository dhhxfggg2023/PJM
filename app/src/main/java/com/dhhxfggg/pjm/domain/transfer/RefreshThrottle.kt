package com.dhhxfggg.pjm.domain.transfer

/** 批量导入时的最小间隔节流状态（纯 JVM，可单测）。 */
internal class RefreshThrottle(
    private val minIntervalMs: Long = 2_000L,
) {
    private var lastRefreshAtMs: Long? = null
    private var running = false

    /** 距下一次允许刷新的等待毫秒数；首次调用无需等待。 */
    fun delayBeforeNext(nowMs: Long): Long {
        val last = lastRefreshAtMs ?: return 0L
        return (minIntervalMs - (nowMs - last)).coerceAtLeast(0L)
    }

    fun tryAcquire(nowMs: Long): Boolean {
        if (running || delayBeforeNext(nowMs) > 0L) return false
        running = true
        lastRefreshAtMs = nowMs
        return true
    }

    fun release() {
        running = false
    }
}
