package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.os.SystemClock
import android.view.Choreographer

/**
 * 慢帧统计，用于定位滑动与动画卡顿。
 *
 * 用 Choreographer 逐帧测量间隔，每 5 秒最多写一条带当前页面路由的日志，
 * 使日志能直接定位到具体页面。
 *
 * 输出节流到每 5 秒一条；没有慢帧时不写。
 */
object FrameMonitor {
    /** 超过此间隔才算慢帧：120Hz 下单帧 8.3ms，24ms 已明显掉帧 */
    private const val JANK_THRESHOLD_MS = 24L

    /** 超过此间隔说明界面本就没有新帧，不计入慢帧 */
    private const val IDLE_RESET_MS = 300L

    private const val REPORT_WINDOW_MS = 5000L

    /** 当前页面路由，由导航层更新 */
    @Volatile
    var currentScreen: String = ""

    private var lastFrameNanos = 0L
    private var windowStartMs = 0L
    private var slowFrameCount = 0
    private var worstFrameMs = 0L
    private var started = false

    private val callback =
        object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!started) return
                val gapMs = (frameTimeNanos - lastFrameNanos) / 1_000_000
                val idle = lastFrameNanos == 0L || gapMs > IDLE_RESET_MS
                lastFrameNanos = frameTimeNanos
                if (!idle && gapMs > JANK_THRESHOLD_MS) {
                    slowFrameCount++
                    if (gapMs > worstFrameMs) worstFrameMs = gapMs
                }

                val now = SystemClock.elapsedRealtime()
                if (windowStartMs == 0L) windowStartMs = now
                if (now - windowStartMs >= REPORT_WINDOW_MS) {
                    if (slowFrameCount > 0) {
                        PjmLogger.infoType(
                            "Frame",
                            "慢帧 " + currentScreen + ": " + slowFrameCount + " 次, 最慢 " + worstFrameMs + "ms",
                        )
                    }
                    slowFrameCount = 0
                    worstFrameMs = 0
                    windowStartMs = now
                }
                if (started) Choreographer.getInstance().postFrameCallback(this)
            }
        }

    fun start(context: Context) {
        if (started) return
        // 仅可调试构建启用逐帧 Choreographer 采样；Release 包不挂常驻每帧回调。
        // 用 ApplicationInfo.FLAG_DEBUGGABLE 而非 BuildConfig（本模块未生成 BuildConfig）。
        val debuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return
        started = true
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun stop() {
        started = false
        // doFrame 里的 started 判断已能终止回调链；主动移除回调可立即撤销已排队的那一帧，
        // 避免停止后仍多跑一次，也避免重复 post 留下残留
        Choreographer.getInstance().removeFrameCallback(callback)
        lastFrameNanos = 0L
        windowStartMs = 0L
        slowFrameCount = 0
        worstFrameMs = 0L
    }
}
