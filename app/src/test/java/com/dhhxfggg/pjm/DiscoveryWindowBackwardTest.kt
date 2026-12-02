package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryItem
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryWindow
import com.dhhxfggg.pjm.ui.viewmodel.expandWindowBackward
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 发现页窗口「向左懒加载」的纯逻辑回归测试（不依赖 Android）。
 *
 * 锁定的行为：
 * · 裁剪后的窗口能按全局页序号原样装回历史条目，displayId 不变（播放器状态不重建）；
 * · 起点回退不会越界到负数，也不会装回比可恢复数量更多的条目；
 * · 起点为 0（从未裁剪）或没有历史时是 no-op。
 */
class DiscoveryWindowBackwardTest {
    private fun item(id: Long) =
        DiscoveryItem.Image(
            displayId = id,
            file = File("/tmp/$id.jpg"),
            entity =
                FileEntity(
                    relativePath = "images/$id.jpg",
                    name = "$id.jpg",
                    size = 1L,
                    category = "images",
                    lastModified = 0L,
                    isImage = true,
                    extension = "jpg",
                    contentHash = null,
                ),
        )

    @Test
    fun expandWindowBackwardRestoresHistoryWithStableIds() {
        val current = DiscoveryWindow(baseIndex = 200, items = listOf(item(201), item(202)))
        val history = listOf(item(199), item(200))
        val expanded = expandWindowBackward(current, count = 2, history = history)

        assertEquals(198, expanded.baseIndex)
        // 历史按 [base-take, base-1] 的顺序装回：第一个历史条目落到 198
        assertEquals(listOf(199L, 200L, 201L, 202L), expanded.items.map { it.displayId })
        assertFalse(expanded.canLoadEarlier.not())
    }

    @Test
    fun expandWindowBackwardNeverMovesBaseBelowZero() {
        val current = DiscoveryWindow(baseIndex = 1, items = listOf(item(1)))
        val expanded = expandWindowBackward(current, count = 100, history = listOf(item(0)))
        assertEquals(0, expanded.baseIndex)
        assertEquals(listOf(0L, 1L), expanded.items.map { it.displayId })
        assertFalse(expanded.canLoadEarlier)
    }

    @Test
    fun expandWindowBackwardNoOpAtZeroOrEmptyHistory() {
        val atZero = DiscoveryWindow(baseIndex = 0, items = listOf(item(0)))
        assertTrue(atZero === expandWindowBackward(atZero, 10, listOf(item(-1))))
        val withBase = DiscoveryWindow(baseIndex = 50, items = listOf(item(50)))
        assertTrue(withBase === expandWindowBackward(withBase, 10, emptyList()))
    }
}
