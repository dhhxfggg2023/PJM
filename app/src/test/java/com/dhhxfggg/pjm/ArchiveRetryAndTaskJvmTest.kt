package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.RetryLaunchGate
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 纯 JVM 单测（计入 JaCoCo 覆盖率）：覆盖密码重试占位排队门控、进度卡占位/横幅分离、超长文件名 UTF-8 截断。
 */
class ArchiveRetryAndTaskJvmTest {
    @After
    fun cleanUp() {
        CabinetTasks.resetForTest()
    }

    @Test
    fun retryGateWaitsWhileSlotBusyAndDeliversAllInOrderWithoutDropping() =
        runBlocking {
            val launched = ConcurrentLinkedQueue<Pair<String, String>>()
            val slotBusy = AtomicBoolean(true)
            val gate =
                RetryLaunchGate<Pair<String, String>>(
                    onLaunch = { (item, pwd) ->
                        launched.add(item to pwd)
                        slotBusy.set(true)
                    },
                )

            gate.enqueue(this, "fileA" to "pwA") { slotBusy.get() }
            gate.enqueue(this, "fileB" to "pwB") { slotBusy.get() }
            assertEquals(0, launched.size)
            assertEquals(2, gate.pendingCount)

            delay(300)
            assertEquals("占位未释放时绝不投递", 0, launched.size)

            slotBusy.set(false)
            delay(450)
            assertEquals(listOf("fileA" to "pwA"), launched.toList())

            slotBusy.set(false)
            withTimeout(2000) {
                while (launched.size < 2) delay(30)
            }
            assertEquals(listOf("fileA" to "pwA", "fileB" to "pwB"), launched.toList())
        }

    @Test
    fun terminalProgressKeepsSlotOwnedByCallerAndAutoClearOnlyRemovesBanner() =
        runBlocking {
            val taskId = "re_audit_banner_test"
            assertTrue(CabinetTasks.tryBeginOperation(taskId))
            assertTrue(CabinetTasks.isTaskRunning(taskId))

            // 终态只负责收尾横幅，执行占位必须留给 owner 在 finally 释放：
            // 若此处提前释放，旧任务 finally 之前的窗口里新任务会抢到同一 taskId 并被旧任务清掉。
            CabinetTasks.updateProgress(1f, "round1 done", taskId = taskId)
            assertTrue("进入终态不得提前释放执行占位", CabinetTasks.isTaskRunning(taskId))
            assertFalse("但同一 taskId 不能被第二个任务并发抢占", CabinetTasks.tryBeginOperation(taskId))

            CabinetTasks.endOperation(taskId, keepBanner = true)
            assertFalse("owner 结束时释放占位", CabinetTasks.isTaskRunning(taskId))
            assertTrue(CabinetTasks.tryBeginOperation(taskId))

            Thread.sleep(CabinetTasks.AUTO_CLEAR_DELAY_MS + 500)

            assertTrue("旧横幅定时器到点只能删横幅，绝不能清掉新任务的占位", CabinetTasks.isTaskRunning(taskId))
            assertTrue(
                "旧横幅也必须被清掉",
                CabinetTasks.activeTasks.value.none { it.taskId == taskId },
            )
            CabinetTasks.endOperation(taskId)
        }

    @Test
    fun shouldNotNotifyStoreSuccessWhenPurelyWaitingForPassword() {
        assertFalse(
            com.dhhxfggg.pjm.domain.util.IngestionStatus
                .shouldNotifyStoreSuccess(
                    com.dhhxfggg.pjm.domain.util
                        .IngestionSummary(passwordRequiredCount = 2),
                ),
        )
        assertTrue(
            com.dhhxfggg.pjm.domain.util.IngestionStatus
                .shouldNotifyStoreSuccess(
                    com.dhhxfggg.pjm.domain.util
                        .IngestionSummary(imported = 1, passwordRequiredCount = 1),
                ),
        )
        assertTrue(
            com.dhhxfggg.pjm.domain.util.IngestionStatus
                .shouldNotifyStoreSuccess(
                    com.dhhxfggg.pjm.domain.util
                        .IngestionSummary(skipped = 3, passwordRequiredCount = 1),
                ),
        )
        assertTrue(
            com.dhhxfggg.pjm.domain.util.IngestionStatus
                .shouldNotifyStoreSuccess(
                    com.dhhxfggg.pjm.domain.util
                        .IngestionSummary(),
                ),
        )
    }

    @Test
    fun safeEntryFileNameStripsZipSlipAndTruncatesByUtf8Bytes() {
        assertEquals("a.txt", ArchiveCabinetExtractor.safeEntryFileName("../../etc/a.txt"))
        assertEquals("C_CON_a.txt", ArchiveCabinetExtractor.safeEntryFileName("C:CON_a.txt"))
        val longChinese = "汉".repeat(100) + ".txt"
        val safe = ArchiveCabinetExtractor.safeEntryFileName(longChinese)!!
        val bytes = safe.toByteArray(Charsets.UTF_8).size
        assertTrue("UTF-8 字节数必须 ≤ 240，实际 $bytes", bytes <= 240)
        assertTrue(safe.endsWith(".txt"))
        assertNull(ArchiveCabinetExtractor.safeEntryFileName("../"))
    }
}
