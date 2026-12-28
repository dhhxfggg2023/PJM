package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.backup.RestoreFailureReason
import com.dhhxfggg.pjm.domain.backup.RestoreReport
import com.dhhxfggg.pjm.domain.backup.RestoreReportStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 恢复报告持久化：重启前 commit 落盘、消费前只读、清除彻底。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RestoreReportStoreTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().applicationContext
        RestoreReportStore.clearPending(context)
    }

    @Test
    fun savesSynchronouslyAndPeekDoesNotConsume() {
        val report = RestoreReport(success = false, failureReason = RestoreFailureReason.BAD_PASSWORD, rollbackAttempted = false)
        RestoreReportStore.savePending(context, report)
        val prefsFile = File(File(context.applicationInfo.dataDir, "shared_prefs"), RestoreReportStore.PREFS_FILE_NAME + ".xml")
        assertTrue("必须用 commit() 同步落盘，避免重启后丢失", prefsFile.isFile)
        assertEquals(report, RestoreReportStore.peekPending(context))
        assertEquals(report, RestoreReportStore.peekPending(context))
        RestoreReportStore.clearPending(context)
        assertNull(RestoreReportStore.peekPending(context))
    }

    @Test
    fun corruptStoredStringReturnsNullWithoutThrowing() {
        context
            .getSharedPreferences(RestoreReportStore.PREFS_FILE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("pending_report", "{broken")
            .commit()
        assertNull(RestoreReportStore.peekPending(context))
    }
}
