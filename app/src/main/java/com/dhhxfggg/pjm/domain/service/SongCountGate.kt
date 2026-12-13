package com.dhhxfggg.pjm.domain.service

/**
 * 「播完一首」的重复信号合并器。
 *
 * 播放器对同一次「播完」会发两个信号（item transition 与 position discontinuity），
 * 必须只计一次；而两个很短的音轨连续播完又是两次不同的事件，必须各计一次。
 *
 * ### 为什么不能用固定时间窗去抖
 * 2 秒窗口会把「两首各 1 秒的音轨」合并成一首，按首数定时因此提前失效。
 * 这里用**事件身份**（旧曲目下标 → 新曲目下标）+ 一个很短的合并窗：
 * - 自动切歌每次下标都不同，连续短音轨也各算一次；
 * - 单曲循环是 i→i，两次完成之间至少隔一首的时长（远大于合并窗）。
 *
 * 抽成独立类是为了能在 JVM 单测里直接钉住这三条边界。
 */
internal class SongCountGate(
    private val windowMs: Long = 250L,
) {
    private var lastFrom = NO_EVENT
    private var lastTo = NO_EVENT
    private var lastAt = Long.MIN_VALUE

    /**
     * 这次信号要不要真的计数。
     *
     * @param nowMs 单调时钟（[android.os.SystemClock.elapsedRealtime]），不能用墙钟：
     *   系统改时间会让窗口失效
     */
    fun shouldCount(
        fromIndex: Int,
        toIndex: Int,
        nowMs: Long,
    ): Boolean {
        val sameEvent = fromIndex == lastFrom && toIndex == lastTo
        if (sameEvent && nowMs - lastAt < windowMs) return false
        lastFrom = fromIndex
        lastTo = toIndex
        lastAt = nowMs
        return true
    }

    /** 换定时档位/重新开始计数时清掉上一次的事件身份 */
    fun reset() {
        lastFrom = NO_EVENT
        lastTo = NO_EVENT
        lastAt = Long.MIN_VALUE
    }

    private companion object {
        const val NO_EVENT = Int.MIN_VALUE
    }
}
