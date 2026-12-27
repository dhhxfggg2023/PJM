package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.ChainProgress
import com.dhhxfggg.pjm.domain.util.IngestionProgress
import com.dhhxfggg.pjm.domain.util.ProgressChains
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同链路多动作的进度映射与阶段边界（纯 JVM，无 Android 依赖）。 */
class ChainProgressTest {
    @Test
    fun normalizeDropsNonIncreasingBoundsAndAlwaysEndsAtOne() {
        assertEquals(listOf(0.5f, 1f), ChainProgress.normalize(listOf(0f, 0.5f, 0.5f, 0.3f, 1.2f)))
        assertEquals(listOf(1f), ChainProgress.normalize(emptyList()))
        assertEquals(listOf(1f), ChainProgress.normalize(listOf(0f, 0f)))
    }

    @Test
    fun atMapsEachActionIntoItsOwnSpan() {
        val bounds = ProgressChains.INGESTION
        assertEquals(0f, ChainProgress.at(bounds, 0, 0f), 0.0001f)
        assertEquals(0.06f, ChainProgress.at(bounds, 0, 1f), 0.0002f)
        assertEquals(0.45f, ChainProgress.at(bounds, 1, 0.5f), 0.0002f)
        assertEquals(0.84f, ChainProgress.at(bounds, 1, 1f), 0.0002f)
        assertEquals(0.94f, ChainProgress.at(bounds, 2, 1f), 0.0002f)
        assertEquals(0.958f, ChainProgress.at(bounds, 3, 0.3f), 0.0002f)
    }

    @Test
    fun trackerIsMonotonicAndOnlyCompleteReachesOne() {
        val bounds = ProgressChains.BILI_IMPORT
        val tracker = ChainProgress.Tracker(bounds)
        assertEquals(0f, tracker.progress(), 0.0001f)
        assertEquals(0.41f, tracker.report(0, 0.5f), 0.0002f)
        assertEquals(0.41f, tracker.report(0, 0.2f), 0.0002f)
        assertEquals(0.82f, tracker.report(0, 1f), 0.0002f)
        assertEquals(0.82f, tracker.report(1, 0f), 0.0002f)
        assertEquals(0.88f, tracker.report(1, 0.5f), 0.0002f)
        assertEquals(0.94f, tracker.report(1, 1f), 0.0002f)
        assertEquals(0.9995f, tracker.report(2, 1f), 0.0001f)
        assertFalse("最后一个动作结束前不能显示 100%", tracker.progress() >= 1f)
        assertEquals(1f, tracker.complete(), 0.0001f)
        assertEquals(1f, tracker.progress(), 0.0001f)
    }

    @Test
    fun chainBoundsShareIngestionStagesAsSingleSourceOfTruth() {
        assertEquals(ProgressChains.INGESTION, IngestionProgress.STAGE_BOUNDS)
        assertEquals(listOf(0.88f, 1f), ProgressChains.ENCRYPT)
        assertEquals(listOf(0.82f, 0.94f, 1f), ProgressChains.BILI_IMPORT)
        assertTrue(ProgressChains.INGESTION.last() == 1f)
    }
}
