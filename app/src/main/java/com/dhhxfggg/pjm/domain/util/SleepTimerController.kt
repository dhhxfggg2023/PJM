package com.dhhxfggg.pjm.domain.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 睡眠定时器的状态。
 *
 * 定时器必须活在**进程**里，而不是页面里：
 * 用户设了「30 分钟后停止」然后返回列表，页面协程被取消，定时器随之消失，
 * 而后台播放服务照放不误 —— 等于没设（#197）。
 *
 * 这里用进程级单例持有状态：[com.dhhxfggg.pjm.domain.service.AudioPlaybackService]
 * 读它并在到点时暂停播放，页面只负责设置与显示。
 *
 * 分钟制与按首数制严格互斥：设置其一时另一个清零，
 * 保证同一时刻只有一条计时路径在跑。
 */
object SleepTimerController {
    /**
     * 定时器状态。
     *
     * @param minutes 分钟制剩余分钟数（0 = 未启用）
     * @param songs 按首数制还要再播几首（0 = 未启用）
     * @param leftMs 分钟制剩余毫秒，只用于界面显示
     * @param deadlineAtMs 分钟制的到期时刻（墙钟）。存绝对时刻而不是「剩余毫秒」：
     *   服务晚些才起来时仍能算出真实剩余时间，不会把计时重新拉长一遍。
     */
    data class State(
        val minutes: Int = 0,
        val songs: Int = 0,
        val leftMs: Long = 0L,
        val deadlineAtMs: Long = 0L,
    )

    private val _state = MutableStateFlow(State())

    /** 当前定时状态；界面订阅它显示剩余时间，服务读它执行暂停 */
    val state: StateFlow<State> = _state.asStateFlow()

    /** 设置分钟制（0 = 关闭）；同时清掉按首数制 */
    fun setMinutes(minutes: Int) {
        val safe = minutes.coerceAtLeast(0)
        _state.value =
            if (safe == 0) {
                State()
            } else {
                State(
                    minutes = safe,
                    leftMs = safe * 60_000L,
                    deadlineAtMs = System.currentTimeMillis() + safe * 60_000L,
                )
            }
    }

    /** 设置按首数制（0 = 关闭）；同时清掉分钟制 */
    fun setSongs(songs: Int) {
        val safe = songs.coerceAtLeast(0)
        _state.value = if (safe == 0) State() else State(songs = safe)
    }

    /** 关闭定时（到点、手动取消、播完指定首数都走这里） */
    fun clear() {
        _state.value = State()
    }

    /**
     * 刷新分钟制的剩余时间显示。
     *
     * 只在分钟制生效时更新：按首数制没有「剩余时间」可言，
     * 被误清零会让界面上「定时 N 首」变成「未设置」。
     */
    internal fun updateLeftMs(leftMs: Long) {
        _state.update { current ->
            if (current.minutes <= 0) return@update current
            if (current.leftMs == leftMs) return@update current
            current.copy(leftMs = leftMs)
        }
    }
}
