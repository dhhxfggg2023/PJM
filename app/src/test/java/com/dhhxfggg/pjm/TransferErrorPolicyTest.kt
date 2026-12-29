package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.TransferErrorKind
import com.dhhxfggg.pjm.domain.transfer.TransferErrorPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 上传失败分类：全局致命错误熔断整批，瞬时错误重试，取消不算失败。 */
class TransferErrorPolicyTest {
    @Test
    fun authErrorsAreFatalAndNotRetriedTenThousandTimes() {
        assertEquals(TransferErrorKind.FATAL_AUTH, TransferErrorPolicy.classify("HTTP 401"))
        assertEquals(TransferErrorKind.FATAL_AUTH, TransferErrorPolicy.classify("{\"ok\":false,\"error\":\"auth\",\"upgrade\":1}"))
        assertEquals(TransferErrorKind.FATAL_AUTH, TransferErrorPolicy.classify("服务端回证无效"))
        assertTrue(TransferErrorPolicy.isFatalBatchError(TransferErrorKind.FATAL_AUTH))
    }

    @Test
    fun diskFullAndFat32AndBadCategoryAbortBatch() {
        assertEquals(TransferErrorKind.FATAL_DISK, TransferErrorPolicy.classify("{\"ok\":false,\"error\":\"电脑可用磁盘空间不足\"}"))
        assertEquals(TransferErrorKind.FATAL_FORMAT, TransferErrorPolicy.classify("目标磁盘是 FAT32，单文件不能超过 4GB"))
        assertEquals(TransferErrorKind.FATAL_REQUEST, TransferErrorPolicy.classify("{\"ok\":false,\"error\":\"bad category\"}"))
        assertEquals(TransferErrorKind.FATAL_FORMAT, TransferErrorPolicy.classify("fast fat32 limit"))
        assertTrue(TransferErrorPolicy.isFatalBatchError(TransferErrorKind.FATAL_DISK))
        assertTrue(TransferErrorPolicy.isFatalBatchError(TransferErrorKind.FATAL_FORMAT))
        assertTrue(TransferErrorPolicy.isFatalBatchError(TransferErrorKind.FATAL_REQUEST))
    }

    @Test
    fun cancellationAndSocketDropsAreNotFatalBatchErrors() {
        assertEquals(TransferErrorKind.CANCELLED, TransferErrorPolicy.classify("已取消"))
        assertEquals(TransferErrorKind.TRANSIENT, TransferErrorPolicy.classify("Connection reset by peer"))
        assertEquals(TransferErrorKind.TRANSIENT, TransferErrorPolicy.classify("Read timed out"))
        assertFalse(TransferErrorPolicy.isFatalBatchError(TransferErrorKind.CANCELLED))
        assertFalse(TransferErrorPolicy.isFatalBatchError(TransferErrorKind.TRANSIENT))
    }

    @Test
    fun clockSkewBeyondWindowIsExplainedByServerTimeHeader() {
        val now = 1_700_000_000_000L
        val skewMsg = TransferErrorPolicy.describeAuthError((now - 600_000L).toString(), now)
        assertTrue("必须指出时钟偏差而不是误导重启: $skewMsg", skewMsg.contains("时间"))
        val normalMsg = TransferErrorPolicy.describeAuthError(now.toString(), now)
        assertFalse(normalMsg.contains("相差超过"))
    }
}
