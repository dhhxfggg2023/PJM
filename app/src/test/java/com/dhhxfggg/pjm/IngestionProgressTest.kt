package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.IngestionProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 入库链路四动作共享一条分色进度条的纯 JVM 单测。 */
class IngestionProgressTest {
    @Test
    fun byteProgressNeverFillsPrepareOrProcessSegmentPrematurely() {
        val progress = IngestionProgress(1000L, 2)
        progress.onPrepareBytes(1000L)
        var snap = progress.snapshot()
        assertEquals(0.95f, snap.segments[0], 0.0001f)
        assertEquals(0f, snap.segments[1], 0.0001f)
        assertEquals(0.057f, snap.progress, 0.0002f)
        assertFalse(snap.progress >= 1f)

        progress.onUnitPrepared()
        progress.onProcessBytes(2000L)
        snap = progress.snapshot()
        assertEquals(0.95f, snap.segments[0], 0.0001f)
        assertEquals(0.95f, snap.segments[1], 0.0001f)
        assertEquals(0.057f + 0.78f * 0.95f, snap.progress, 0.0002f)
    }

    @Test
    fun stagesAdvanceInOrderAndCompleteIsTheOnlyPathToOne() {
        val progress = IngestionProgress(100L, 2)
        progress.onUnitPrepared()
        progress.onUnitProcessed()
        var snap = progress.snapshot()
        assertEquals(0.5f, snap.segments[0], 0.0001f)
        assertEquals(0f, snap.segments[1], 0.0001f)
        assertFalse(snap.progress >= 1f)

        progress.onUnitPrepared()
        progress.onUnitProcessed()
        snap = progress.snapshot()
        assertEquals(1f, snap.segments[0], 0.0001f)
        assertEquals(1f, snap.segments[1], 0.0001f)
        assertEquals(0.84f, snap.progress, 0.0001f)

        progress.onUnitSettled()
        progress.onUnitSettled()
        snap = progress.snapshot()
        assertEquals(1f, snap.segments[2], 0.0001f)
        assertEquals(0.94f, snap.progress, 0.0001f)

        progress.onFinalizing(0f)
        snap = progress.snapshot()
        assertEquals(0.94f, snap.progress, 0.0001f)
        progress.onFinalizing(1f)
        snap = progress.snapshot()
        assertEquals(0.99f, snap.segments[3], 0.0001f)
        assertTrue("刷新返回但尚未 complete 时不能到 100%", snap.progress < 1f)

        snap = progress.complete()
        assertEquals(1f, snap.progress, 0.0001f)
        assertEquals(listOf(1f, 1f, 1f, 1f), snap.segments)
        assertEquals(1f, progress.snapshot().progress, 0.0001f)
    }

    @Test
    fun finalizingFillsEarlierStagesAndNeverReturnsOne() {
        val progress = IngestionProgress(100L, 3)
        progress.onFinalizing(1f)
        val snap = progress.snapshot()
        assertEquals(listOf(1f, 1f, 1f, 0.99f), snap.segments)
        assertTrue(snap.progress < 1f)
        assertEquals(1f, progress.complete().progress, 0.0001f)
    }

    @Test
    fun concurrentUnitPreparedNeverRegressesOnLaterByteCallbacks() {
        val progress = IngestionProgress(10_000L, 2)
        progress.onUnitPrepared()
        val afterPrepared = progress.snapshot()
        progress.onPrepareBytes(10L)
        progress.onUnitSettled()
        val afterLateCalls = progress.snapshot()
        assertEquals(0.5f, afterPrepared.segments[0], 0.0001f)
        // 晚到的 prepare 字节上报不能把已被 onUnitPrepared 抬到 0.5 的准备段拉回去
        assertEquals(0.5f, afterLateCalls.segments[0], 0.0001f)
        assertEquals(0.5f, afterLateCalls.segments[2], 0.0001f)
        assertTrue(afterLateCalls.progress > afterPrepared.progress)
        assertTrue(afterLateCalls.progress < 1f)

        progress.onFinalizing(0.5f)
        progress.onUnitSettled()
        val afterFinalizing = progress.snapshot()
        assertEquals(1f, afterFinalizing.segments[0], 0.0001f)
        assertEquals(1f, afterFinalizing.segments[2], 0.0001f)
        assertTrue(afterFinalizing.progress > afterLateCalls.progress)
        assertTrue(afterFinalizing.progress < 1f)
    }

    @Test
    fun concurrentUpdatesAreMonotonicAndBounded() {
        val progress = IngestionProgress(10_000L, 4)
        val threads =
            List(4) { t ->
                Thread {
                    repeat(200) {
                        progress.onPrepareBytes(3L)
                        progress.onProcessBytes(7L)
                        progress.onUnitPrepared()
                        progress.onUnitProcessed()
                        progress.onUnitSettled()
                    }
                }.also { it.name = "progress-$t" }
            }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        val snap = progress.snapshot()
        assertEquals(listOf(1f, 1f, 1f, 0f), snap.segments)
        assertTrue(snap.progress < 1f)
        assertEquals(1f, progress.complete().progress, 0.0001f)
    }
}
