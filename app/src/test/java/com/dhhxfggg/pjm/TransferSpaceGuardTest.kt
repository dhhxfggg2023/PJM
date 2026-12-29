package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.TransferErrorKind
import com.dhhxfggg.pjm.domain.transfer.TransferErrorPolicy
import com.dhhxfggg.pjm.domain.transfer.TransferSpaceGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手机取回磁盘安全底线：绝不允许传输把系统分区写满导致手机卡死或应用损坏。 */
class TransferSpaceGuardTest {
    @Test
    fun reserveIsAtLeastTwoGbOrOnePercentOfCapacity() {
        val gb = 1024L * 1024 * 1024
        assertEquals(2 * gb, TransferSpaceGuard.reserveBytes(64 * gb))
        assertEquals(2 * gb, TransferSpaceGuard.reserveBytes(0L))
        assertEquals(512 * gb / 100L, TransferSpaceGuard.reserveBytes(512 * gb))
    }

    @Test
    fun precheckRejectsWhenSelectedFilesWouldCrossReserveLine() {
        val gb = 1024L * 1024 * 1024
        // 可用 10GB，选 8GB：10 - 8 = 2GB >= 底线 2GB -> 允许
        val ok = TransferSpaceGuard.precheck(usableBytes = 10 * gb, reserveBytes = 2 * gb, incomingBytes = 8 * gb)
        assertTrue(ok.ok)
        // 可用 10GB，选 8.5GB：10 - 8.5 = 1.5GB < 2GB -> 拒绝
        val no = TransferSpaceGuard.precheck(usableBytes = 10 * gb, reserveBytes = 2 * gb, incomingBytes = (8.5 * gb).toLong())
        assertFalse(no.ok)
        assertEquals((0.5 * gb).toLong(), no.shortByBytes)
        // 错误原因必须被归类为 FATAL_DISK（触发整批熔断而不是继续写 5000 个文件）
        val kind = TransferErrorPolicy.classify(no.reason)
        assertEquals(TransferErrorKind.FATAL_DISK, kind)
    }

    @Test
    fun unknownUsableSpaceDoesNotBlockEveryWrite() {
        assertTrue(TransferSpaceGuard.precheck(usableBytes = 0L, reserveBytes = 2 * 1024 * 1024 * 1024, incomingBytes = Long.MAX_VALUE / 2).ok)
        assertTrue(TransferSpaceGuard.canWriteNext(usableBytes = 0L, reserveBytes = 1024L, nextFileBytes = Long.MAX_VALUE))
    }

    @Test
    fun perFileAndStreamingChecksProtectDuringDownload() {
        val gb = 1024L * 1024 * 1024
        assertTrue(TransferSpaceGuard.canWriteNext(usableBytes = 3 * gb, reserveBytes = 2 * gb, nextFileBytes = gb))
        assertFalse(TransferSpaceGuard.canWriteNext(usableBytes = 3 * gb, reserveBytes = 2 * gb, nextFileBytes = gb + 1))
        assertEquals(16L * 1024 * 1024, TransferSpaceGuard.STREAM_CHECK_INTERVAL_BYTES)
        assertFalse(TransferSpaceGuard.isStreamSpaceStillSafe(usableBytes = 2 * gb - 1, reserveBytes = 2 * gb))
    }
}
