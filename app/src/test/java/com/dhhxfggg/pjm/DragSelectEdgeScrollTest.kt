package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.screen.viewer.dragScrollDelta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长按拖选边缘自动滚动的速度曲线测试。
 *
 * 回归点：相册式多选要求手指停在列表上/下边缘时继续滚动并延伸选区。
 * 速度必须「在边缘外为 0、越贴边越快、且不超过上限」，否则要么边缘
 * 滚不动（选不到屏幕外的项），要么一帧飞过半屏（选区跳行）。
 */
class DragSelectEdgeScrollTest {
    private val height = 1000f
    private val edge = 80f
    private val maxSpeed = 28f

    private fun delta(y: Float) = dragScrollDelta(y, 0f, height, edge, maxSpeed)

    @Test
    fun middle_does_not_scroll() {
        assertEquals(0f, delta(height / 2), 0.0001f)
    }

    @Test
    fun top_edge_scrolls_up_and_faster_closer_to_edge() {
        val nearEdge = delta(10f)
        val farther = delta(60f)
        assertTrue(nearEdge < 0f)
        assertTrue(farther < 0f)
        assertTrue(nearEdge < farther)
    }

    @Test
    fun bottom_edge_scrolls_down_and_faster_closer_to_edge() {
        val nearEdge = delta(height - 10f)
        val farther = delta(height - 60f)
        assertTrue(nearEdge > 0f)
        assertTrue(farther > 0f)
        assertTrue(nearEdge > farther)
    }

    @Test
    fun speed_never_exceeds_cap() {
        assertTrue(kotlin.math.abs(delta(0f)) <= maxSpeed + 0.0001f)
        assertTrue(kotlin.math.abs(delta(height)) <= maxSpeed + 0.0001f)
    }
}
