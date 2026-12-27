package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.OperationTask
import com.dhhxfggg.pjm.ui.component.aggregateProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    }

    @Test
    fun emptyTasksYieldZero() {
        val agg = aggregateProgress(emptyList())
        assertEquals(0f, agg.progress, 0.0001f)
        assertTrue(agg.stages.isEmpty())
        assertFalse(agg.isIndeterminate)
    }
}
