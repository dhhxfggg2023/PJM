package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.CabinetTaskScheduler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 纯 JVM 单测（计入 JaCoCo 覆盖率）：验证 CabinetTaskScheduler 的 FIFO、并行与外部占位等待。
 */
class CabinetTaskSchedulerTest {
    private class TestRig(
        slotRetryMs: Long = 30L,
        onIdleExtra: () -> Unit = {},
    ) {
        val mainQueue = ConcurrentLinkedQueue<() -> Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val activeSlots = mutableSetOf<String>()
        val stoppedIds = mutableListOf<Int>()
        val endedTaskIds = mutableListOf<String>()
        var completedAtIdle = -1
        var completedCount = 0
            @Synchronized get

            @Synchronized set

        val scheduler =
            CabinetTaskScheduler(
                scope = scope,
                tryBeginOperation = { id -> synchronized(activeSlots) { activeSlots.add(id) } },
                endOperation = { id ->
                    synchronized(activeSlots) { activeSlots.remove(id) }
                    endedTaskIds += id
                },
                clearProgress = { id -> synchronized(activeSlots) { activeSlots.remove(id) } },
                onIdle = { lastId ->
                    completedAtIdle = completedCount
                    stoppedIds += lastId
                    scope.cancel()
                    onIdleExtra()
                },
                postMain = { mainQueue.add(it) },
                slotRetryDelayMs = slotRetryMs,
            )

        fun pump() {
            while (true) {
                val task = mainQueue.poll() ?: break
                task()
            }
        }

        suspend fun pumpUntil(
            label: String,
            condition: () -> Boolean,
        ) {
            try {
                withTimeout(2000) {
                    while (!condition()) {
                        pump()
                        delay(10)
                    }
                }
            } finally {
                pump()
            }
        }

        fun releaseExternalSlot(id: String) {
            synchronized(activeSlots) { activeSlots.remove(id) }
        }

        fun occupyExternalSlot(id: String): Boolean = synchronized(activeSlots) { activeSlots.add(id) }

        fun close() {
            scope.cancel()
        }
    }

    @Test
    fun secondBatchQueuesWithoutStoppingFirstAndRunsInFifoOrder() =
        runBlocking {
            val rig = TestRig()
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val releaseSecond = CompletableDeferred<Unit>()
            val started = mutableListOf<String>()
            val completed = mutableListOf<String>()

            try {
                rig.scheduler.submit("store", 1) {
                    started += "1"
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                    completed += "1"
                    rig.completedCount = 1
                }
                withTimeout(2000) { firstStarted.await() }

                rig.scheduler.submit("store", 2) {
                    started += "2"
                    secondStarted.complete(Unit)
                    releaseSecond.await()
                    completed += "2"
                    rig.completedCount = 2
                }
                rig.pump()
                assertEquals("入队第二批绝不能停服", 0, rig.stoppedIds.size)
                assertEquals(listOf("1"), started)

                releaseFirst.complete(Unit)
                rig.pumpUntil("第二批应紧接第一批启动") { started.size == 2 }
                assertEquals(listOf("1"), completed)
                assertEquals("第一批完成第二批在跑时仍不停服", 0, rig.stoppedIds.size)

                releaseSecond.complete(Unit)
                rig.pumpUntil("全部完成后停服一次") { rig.stoppedIds.isNotEmpty() }
                assertEquals(listOf("1", "2"), completed)
                assertEquals(listOf(2), rig.stoppedIds)
                assertEquals(2, rig.completedAtIdle)
            } finally {
                rig.close()
            }
        }

    @Test
    fun storeAndEncryptRunInParallelAndStopOnlyAfterBothFinish() =
        runBlocking {
            val rig = TestRig()
            val releaseStore = CompletableDeferred<Unit>()
            val releaseEncrypt = CompletableDeferred<Unit>()
            val storeStarted = CompletableDeferred<Unit>()
            val encryptStarted = CompletableDeferred<Unit>()

            try {
                rig.scheduler.submit("store", 1) {
                    storeStarted.complete(Unit)
                    releaseStore.await()
                    rig.completedCount = 1
                }
                rig.scheduler.submit("encrypt", 2) {
                    encryptStarted.complete(Unit)
                    releaseEncrypt.await()
                    rig.completedCount = 2
                }
                withTimeout(2000) {
                    storeStarted.await()
                    encryptStarted.await()
                }

                releaseStore.complete(Unit)
                rig.pumpUntil("store 完成收尾已执行") { rig.endedTaskIds.contains("store") }
                assertEquals("入库完成但加密还在跑，不得停服", 0, rig.stoppedIds.size)

                releaseEncrypt.complete(Unit)
                rig.pumpUntil("两个任务都结束后才停服") { rig.stoppedIds.isNotEmpty() }
                assertEquals(listOf(2), rig.stoppedIds)
            } finally {
                rig.close()
            }
        }

    @Test
    fun externalSlotHolderDoesNotDropOrStartEarlyAndAutoRetries() =
        runBlocking {
            val rig = TestRig()
            var startedCount = 0
            assertTrue(rig.occupyExternalSlot("encrypt"))

            try {
                rig.scheduler.submit("encrypt", 5) {
                    startedCount++
                    rig.completedCount = startedCount
                }
                delay(120)
                rig.pump()
                assertEquals("外部占用占位期间不得提前开跑", 0, startedCount)
                assertEquals("外部占用占位期间不得停服丢弃队列", 0, rig.stoppedIds.size)

                rig.releaseExternalSlot("encrypt")
                rig.pumpUntil("外部释放占位后自动重试并启动") { rig.stoppedIds.isNotEmpty() }
                assertEquals(1, startedCount)
                assertEquals(listOf(5), rig.stoppedIds)
            } finally {
                rig.close()
            }
        }

    @Test
    fun queuedTaskWaitingOnExternalSlotPreventsIdleStopWhenOtherTaskFinishes() =
        runBlocking {
            val rig = TestRig(slotRetryMs = 30L)
            val releaseStore = CompletableDeferred<Unit>()
            val storeStarted = CompletableDeferred<Unit>()
            var encryptExecuted = 0
            assertTrue(rig.occupyExternalSlot("encrypt"))

            try {
                rig.scheduler.submit("store", 4) {
                    storeStarted.complete(Unit)
                    releaseStore.await()
                }
                withTimeout(2000) { storeStarted.await() }

                rig.scheduler.submit("encrypt", 5) { encryptExecuted++ }
                releaseStore.complete(Unit)
                rig.pumpUntil("store 完成收尾已执行") { rig.endedTaskIds.contains("store") }

                assertEquals("encrypt 队列仍在外部占位等待时不得因 store 完成而停服", 0, rig.stoppedIds.size)
                assertEquals(0, encryptExecuted)

                rig.releaseExternalSlot("encrypt")
                rig.pumpUntil("排队加密批自动执行并在结束后停服") { rig.stoppedIds.isNotEmpty() }
                assertEquals(1, encryptExecuted)
                assertEquals(listOf(5), rig.stoppedIds)
            } finally {
                rig.close()
            }
        }
}
