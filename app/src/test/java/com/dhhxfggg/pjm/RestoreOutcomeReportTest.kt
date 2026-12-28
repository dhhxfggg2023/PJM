package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.backup.RestoreFailureReason
import com.dhhxfggg.pjm.domain.backup.RestoreReport
import com.dhhxfggg.pjm.domain.backup.RestoreReportCodec
import com.dhhxfggg.pjm.domain.backup.restoreFailureReasonResId
import com.dhhxfggg.pjm.domain.backup.rollbackStepResId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 全量恢复报告编解码与原因映射的纯 JVM 契约（计入 JaCoCo）。 */
class RestoreOutcomeReportTest {
    @Test
    fun codecRoundTripsSuccessAndFailureFields() {
        val success = RestoreReport(success = true, restoredCounts = mapOf("memoryHot" to 12, "knowledge" to 3))
        assertEquals(success, RestoreReportCodec.decode(RestoreReportCodec.encode(success)))
        val failure =
            RestoreReport(
                success = false,
                failureReason = RestoreFailureReason.IO_ERROR,
                rollbackAttempted = true,
                rollbackFailedSteps = listOf("database", "knowledge"),
                rollbackBackupRetained = true,
            )
        assertEquals(failure, RestoreReportCodec.decode(RestoreReportCodec.encode(failure)))
    }

    @Test
    fun corruptJsonAndUnknownReasonNeverThrow() {
        assertNull(RestoreReportCodec.decode(null))
        assertNull(RestoreReportCodec.decode(""))
        assertNull(RestoreReportCodec.decode("not json"))
        assertNull(RestoreReportCodec.decode("{}"))
        val decoded = RestoreReportCodec.decode("{\"success\":false,\"failureReason\":\"FUTURE_REASON\",\"rollbackFailedSteps\":[\"database\"]}")
        assertEquals(RestoreFailureReason.UNKNOWN, decoded?.failureReason)
        assertEquals(listOf("database"), decoded?.rollbackFailedSteps)
    }

    @Test
    fun reasonAndStepMappingsCoverAllKnownValues() {
        val expected =
            mapOf(
                RestoreFailureReason.BAD_PASSWORD to R.string.pjm_restore_report_bad_password,
                RestoreFailureReason.INVALID_FORMAT to R.string.pjm_restore_report_invalid_format,
                RestoreFailureReason.SCHEMA_TOO_NEW to R.string.pjm_restore_report_schema_too_new,
                RestoreFailureReason.INTEGRITY_FAILED to R.string.pjm_restore_report_integrity_failed,
                RestoreFailureReason.ENTRY_OR_PATH_REJECTED to R.string.pjm_restore_report_entry_rejected,
                RestoreFailureReason.CHECKSUM_MISMATCH to R.string.pjm_restore_report_checksum,
                RestoreFailureReason.IO_ERROR to R.string.pjm_restore_report_io_error,
                RestoreFailureReason.UNKNOWN to R.string.pjm_restore_report_unknown,
            )
        for (reason in RestoreFailureReason.entries) {
            assertEquals("reason=$reason", expected[reason], restoreFailureReasonResId(reason))
        }
        assertEquals(R.string.pjm_restore_step_database, rollbackStepResId("database"))
        assertEquals(R.string.pjm_restore_step_preferences, rollbackStepResId("preferences"))
        assertEquals(R.string.pjm_restore_step_memory_archive, rollbackStepResId("memory_archive"))
        assertEquals(R.string.pjm_restore_step_knowledge, rollbackStepResId("knowledge"))
        assertNull(rollbackStepResId("unknown_step"))
    }
}
