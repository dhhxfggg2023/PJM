package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.OperationTask
import com.dhhxfggg.pjm.ui.component.aggregateProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 浮点分段边界允许 1 ULP 左右的误差，按段比对而不是逐位相等。 */
private fun assertFloats(
    expected: List<Float>,
    actual: List<Float>,
) {
    assertEquals(expected.size, actual.size)
    expected.forEachIndexed { i, v -> assertEquals("index $i", v, actual[i], 0.0002f) }
}

/**
 * 多操作共享一条进度条的分段聚合规则：
 * 不同操作各占一段独立颜色，总进度是各段按自身完成度加权之和；
 * 只有全部操作完成才到 100%，单个操作先满不会让整条到 100%。
 */
class SharedProgressAggregateTest {
    @Test
    fun oneFinishedTaskAndOneRunningTaskDoesNotReach100() {
        val agg =
            aggregateProgress(
                listOf(
                    OperationTask(taskId = "a", progress = 1f, isActive = true, message = "完成 A"),
                    OperationTask(taskId = "b", progress = 0.4f, isActive = true, message = "正在 B"),
                ),
            )
        assertEquals(0.7f, agg.progress, 0.0001f)
        assertEquals(listOf(0.5f, 1f), agg.stages)
        assertEquals(listOf(1f, 0.4f), agg.segmentProgress)
        assertEquals("正在 B（1/2）", agg.message)
        assertEquals(1, agg.activeSegmentIndex)
    }

    @Test
    fun allTasksFinishedReach100() {
        val agg =
            aggregateProgress(
                listOf(
                    OperationTask(taskId = "a", progress = 1f, isActive = true, message = "完成 A"),
                    OperationTask(taskId = "b", progress = 1f, isActive = true, message = "完成 B"),
                ),
            )
        assertEquals(1f, agg.progress, 0.0001f)
        assertEquals(listOf(1f, 1f), agg.segmentProgress)
    }

    @Test
    fun singleTaskKeepsItsOwnStagesAndProgress() {
        val agg =
            aggregateProgress(
                listOf(
                    OperationTask(taskId = "dup", progress = 0.6f, isActive = true, message = "查重", stages = listOf(0.45f, 0.75f, 0.92f, 1f)),
                ),
            )
        assertEquals(0.6f, agg.progress, 0.0001f)
        assertEquals("查重", agg.message)
        assertFloats(listOf(0.45f, 0.75f, 0.92f, 1f), agg.stages)
        assertFloats(listOf(1f, 0.5f, 0f, 0f), agg.segmentProgress)
        assertEquals(1, agg.activeSegmentIndex)
    }

    @Test
    fun parallelTasksKeepTheirOwnStagesAndOnlyReach100WhenAllDone() {
        val agg =
            aggregateProgress(
                listOf(
                    OperationTask(taskId = "dup", progress = 1f, isActive = true, message = "完成查重", stages = listOf(0.45f, 0.75f, 0.92f, 1f)),
                    OperationTask(taskId = "store", progress = 0.25f, isActive = true, message = "正在导入", stages = listOf(0.06f, 0.84f, 0.94f, 1f)),
                ),
            )
        assertEquals(0.625f, agg.progress, 0.0001f)
        assertFloats(listOf(0.225f, 0.375f, 0.46f, 0.5f, 0.53f, 0.92f, 0.97f, 1f), agg.stages)
        assertFloats(listOf(1f, 1f, 1f, 1f, 1f, 0.19f / 0.78f, 0f, 0f), agg.segmentProgress)
        assertEquals(5, agg.activeSegmentIndex)
    }

    @Test
    fun emptyTasksYieldZero() {
        val agg = aggregateProgress(emptyList())
        assertEquals(0f, agg.progress, 0.0001f)
        assertTrue(agg.stages.isEmpty())
        assertFalse(agg.isIndeterminate)
    }
}
