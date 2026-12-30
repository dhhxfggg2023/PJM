package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.TransferDryRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 传输差异预览纯 JVM 单测：新增/跳过/体积/异常与旧版降级标记。 */
class TransferDryRunTest {
    @Test
    fun summarizesNewSkippedAndTotalBytes() {
        val local =
            listOf(
                TransferDryRun.Item("images|a", 100L),
                TransferDryRun.Item("images|b", 250L),
                TransferDryRun.Item("videos|c", 50L),
            )
        val s = TransferDryRun.summarize(local, setOf("images|a"), pcFreeBytes = 1000L)
        assertEquals(2, s.newCount)
        assertEquals(1, s.skipCount)
        assertEquals(300L, s.wouldTransferBytes)
        assertEquals(0, s.problemCount)
        assertTrue(s.supported)
    }

    @Test
    fun missingLocalFilesCountAsProblems() {
        val local =
            listOf(
                TransferDryRun.Item("images|a", 100L, missingLocally = true),
                TransferDryRun.Item("images|b", 200L),
            )
        val s = TransferDryRun.summarize(local, emptySet())
        assertEquals(1, s.newCount)
        assertEquals(1, s.problemCount)
        assertEquals(200L, s.wouldTransferBytes)
    }

    @Test
    fun insufficientPcSpaceMarksProblem() {
        val s = TransferDryRun.summarize(listOf(TransferDryRun.Item("images|a", 500L)), emptySet(), pcFreeBytes = 100L)
        assertEquals(1, s.problemCount)
    }

    @Test
    fun unsupportedFallbackIsExplicit() {
        assertFalse(TransferDryRun.Summary.UNAVAILABLE.supported)
    }
}
