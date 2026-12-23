package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.CabinetTasks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 并发任务进度模型（O9）：防连点占位、取消标志、进度合并、完成态自动让位。
 *
 * 这些规则原先没有任何直接用例。它们出问题时**不会崩**，只会静默失效：
 * 双击导出写坏同一个临时文件、完整性校验的取消按钮按了没反应、
 * 缩略图同步在别的任务跑着时抢 IO。
 */
class CabinetTasksTest {
    @Before
    fun setUp() {
        CabinetTasks.resetForTest()
    }

    @After
    fun tearDown() {
        CabinetTasks.resetForTest()
    }

    @Test
    fun sameTaskIdCannotStartTwiceButDifferentTaskIdsCan() {
        assertTrue("第一次占位应当成功", CabinetTasks.tryBeginOperation("export"))
        assertFalse("同 id 再次触发必须被挡住（防连点）", CabinetTasks.tryBeginOperation("export"))
        assertTrue("不同 id 允许并发", CabinetTasks.tryBeginOperation("delete"))

        CabinetTasks.endOperation("export")
        assertTrue("释放后可以重新开始", CabinetTasks.tryBeginOperation("export"))
        assertFalse("释放只影响自己，不放开别的任务", CabinetTasks.tryBeginOperation("delete"))
    }

    @Test
    fun clearProgressAlsoReleasesTheOperationSlot() {
        assertTrue(CabinetTasks.tryBeginOperation("sync"))
        CabinetTasks.clearProgress("sync")
        assertTrue("存在只调 clearProgress 而不调 endOperation 的路径，占位必须一并释放", CabinetTasks.tryBeginOperation("sync"))
    }

    @Test
    fun operationIsConsideredActiveBeforeFirstProgressReport() {
        assertFalse("没有任务时不应声称正在忙", CabinetTasks.isOperationActive)
        CabinetTasks.tryBeginOperation("ingest")
        assertTrue("占位后、首次上报进度前也算在进行中，否则后台同步会抢 IO", CabinetTasks.isOperationActive)
        CabinetTasks.endOperation("ingest")
        assertFalse("结束后不再忙", CabinetTasks.isOperationActive)
    }

    @Test
    fun progressIsClampedAndMergedPerTask() {
        CabinetTasks.updateProgress(progress = 1.5f, message = "超上限", taskId = "a")
        CabinetTasks.updateProgress(progress = -0.4f, message = "低于下限", taskId = "b")
        val byId = CabinetTasks.activeTasks.value.associateBy { it.taskId }
        assertEquals("进度必须收敛到 1", 1f, byId.getValue("a").progress, 0.0001f)
        assertEquals("进度必须收敛到 0", 0f, byId.getValue("b").progress, 0.0001f)

        CabinetTasks.updateProgress(progress = 0.3f, message = "进行中", taskId = "a", stages = listOf(0.5f, 1f))
        val updated = CabinetTasks.activeTasks.value.first { it.taskId == "a" }
        assertEquals("同一 taskId 更新而不是重复追加", 2, CabinetTasks.activeTasks.value.size)
        assertEquals("阶段边界要跟着这次写入", listOf(0.5f, 1f), updated.stages)

        // stages = null 表示沿用上一次的分段边界：调用方只需在任务起步时传一次
        CabinetTasks.updateProgress(progress = 0.6f, message = "继续", taskId = "a")
        assertEquals(
            "未传 stages 时不得把分段清空",
            listOf(0.5f, 1f),
            CabinetTasks.activeTasks.value
                .first { it.taskId == "a" }
                .stages,
        )
    }

    @Test
    fun cancelFlagIsSetAndClearedOnRestart() {
        assertFalse("没请求取消时不应报已取消", CabinetTasks.isTaskCancelled("scan"))
        CabinetTasks.requestCancelTask("scan")
        assertTrue("请求取消后任务要能看到标志", CabinetTasks.isTaskCancelled("scan"))

        CabinetTasks.endOperation("scan")
        assertFalse("结束任务必须清掉取消标志", CabinetTasks.isTaskCancelled("scan"))

        CabinetTasks.requestCancelTask("scan")
        assertTrue(CabinetTasks.tryBeginOperation("scan"))
        assertFalse("重新开始前必须清掉上一次的取消标志，否则新任务一开始就自杀", CabinetTasks.isTaskCancelled("scan"))
    }

    @Test
    fun dataVersionOnlyMovesForwardOnRefresh() {
        val before = CabinetTasks.currentDataVersion()
        CabinetTasks.triggerRefresh()
        CabinetTasks.triggerRefresh()
        assertEquals("每次数据变更都必须让版本号前进，缓存才会失效", before + 2, CabinetTasks.currentDataVersion())
    }

    @Test
    fun refreshSignalReplaysLatestAndOperationResultsBroadcast() =
        runBlocking {
            // refreshSignal 是 replay=1：后订阅者也能拿到最近一次刷新信号，
            // 否则界面在信号发出之后才订阅就会永远看不到这次刷新。
            CabinetTasks.triggerRefresh()
            val replayed = kotlinx.coroutines.withTimeoutOrNull(2_000) { CabinetTasks.refreshSignal.first() }
            assertTrue("refreshSignal 必须 replay 最近一次信号", replayed != null)

            // operationResults 只广播给当前订阅者：先订阅再通知才能稳定收到
            val received =
                java.util.concurrent.atomic
                    .AtomicReference<com.dhhxfggg.pjm.domain.util.OperationResult?>(null)
            val job =
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                    CabinetTasks.operationResults.first().let { received.set(it) }
                }
            // 让订阅协程先跑起来，再发通知
            Thread.sleep(100)
            CabinetTasks.notifyResult(
                com.dhhxfggg.pjm.domain.util.OperationResult
                    .Error(action = "x", message = "y"),
            )
            kotlinx.coroutines.withTimeoutOrNull(2_000) { job.join() }
            val result = received.get()
            assertTrue("操作结果必须能送达订阅者", result is com.dhhxfggg.pjm.domain.util.OperationResult.Error)
            assertEquals("x", (result as com.dhhxfggg.pjm.domain.util.OperationResult.Error).action)
        }
}
