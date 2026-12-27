package com.dhhxfggg.pjm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 库内右侧快速滚动滑条的几何契约。
 *
 * 用户反馈：拖到最下面不好拖，因为滑块贴近屏幕底边/系统手势区。
 * 两个根因：
 * 1. 滑轨铺满 fillMaxHeight，滑块 100% 时顶到屏幕最下沿；
 * 2. 拖动用 `position.y / size.height` 算比例，但滑块中心实际行程是
 *    `[thumbPx/2, height - thumbPx/2]`，按在滑块中心时永远到不了 1f，
 *    必须把手指再往下顶到屏幕边缘才行。
 */
class QuickScrollScrubberGeometryTest {
    /** 与滑块中心对齐的拖动比例换算：手指在滑块中心时，轨道顶=0、底=1 */
    private fun fractionFromPointerY(
        pointerY: Float,
        trackHeight: Float,
        thumbHeight: Float,
    ): Float {
        val travel = (trackHeight - thumbHeight).coerceAtLeast(1f)
        return ((pointerY - thumbHeight / 2f) / travel).coerceIn(0f, 1f)
    }

    @Test
    fun draggingThumbCenterToBottomReachesExactlyOne() {
        val track = 800f
        val thumb = 48f
        assertEquals(0f, fractionFromPointerY(thumb / 2f, track, thumb), 0.001f)
        assertEquals(1f, fractionFromPointerY(track - thumb / 2f, track, thumb), 0.001f)
        assertEquals(0.5f, fractionFromPointerY(track / 2f, track, thumb), 0.001f)
    }

    @Test
    fun pointerAtVeryBottomDoesNotNeedPastEdgeOvershoot() {
        // 旧公式 y/height 在滑块中心底部 (track - thumb/2) 只得到 0.97，
        // 差 3% 却要用手指贴边才能补上，正好撞上系统手势区。
        val track = 800f
        val thumb = 48f
        val old = (track - thumb / 2f) / track
        assertTrue("旧映射在滑块中心到底部时确实不到 1", old < 0.99f)
        assertEquals(1f, fractionFromPointerY(track - thumb / 2f, track, thumb), 0.001f)
    }
}
