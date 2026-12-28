package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.backup.BackupRestoreEngine
import com.dhhxfggg.pjm.domain.backup.RestoreFailureReason
import com.dhhxfggg.pjm.domain.backup.RestoreReportStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 全量恢复的结果报告与回滚汇总：阶段一失败持久化 BAD_PASSWORD，提交阶段失败保留回滚目录并报告失败步骤。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RestoreReportAndRollbackTest {
    private lateinit var context: Application
    private lateinit var root: File
    private lateinit var dbFile: File
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        root = context.getDir("br", 0).let { File(it, "r" + (System.nanoTime() % 1_000_000)).apply { mkdirs() } }
        dbFile = File(root, "live.db")
        db =
            Room
                .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        RestoreReportStore.clearPending(context)
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        RestoreReportStore.clearPending(context)
        context.getDir("s", 0).listFiles { f -> f.isDirectory && (f.name.startsWith("rb_") || f.name.startsWith("w_")) }?.forEach { it.deleteRecursively() }
        runCatching { root.deleteRecursively() }
    }

    private fun <T> io(block: suspend () -> T): T =
        Executors.newSingleThreadExecutor().let { exec ->
            try {
                exec.submit<T> { runBlocking { block() } }.get(90, TimeUnit.SECONDS)
            } finally {
                exec.shutdownNow()
            }
        }

    private fun createBackup(): File {
        io { db.chatDao().insertSession(ChatSessionEntity(id = "s1", title = "原始", createdAt = 1L, updatedAt = 2L)) }
        val bak = File(root, "export.pjmbak")
        io { BackupRestoreEngine.createEncryptedBackup(context, db, bak, "pass123456".toCharArray()) }
        return bak
    }

    @Test
    fun badPasswordPersistsTypedReportWithoutTouchingDatabase() {
        val bak = createBackup()
        var closeCalls = 0
        try {
            io {
                BackupRestoreEngine.restoreEncryptedBackup(
                    context = context,
                    source = bak,
                    password = "wrong-pass".toCharArray(),
                    closeLiveDatabase = { closeCalls++ },
                    reopenLiveDatabase = { db },
                    databaseFile = dbFile,
                )
            }
            fail("错误口令必须抛异常")
        } catch (expected: Exception) {
            // expected
        }
        assertEquals(0, closeCalls)
        val report = RestoreReportStore.peekPending(context)
        assertEquals("失败报告必须持久化", false, report?.success)
        assertEquals(RestoreFailureReason.BAD_PASSWORD, report?.failureReason)
        assertFalse("阶段一拒绝不应声称已回滚", report?.rollbackAttempted == true)
    }

    @Test
    fun rollbackFailureRetainsBackupAndRecordsFailedSteps() {
        val bak = createBackup()
        val rbDir = context.getDir("s", 0)
        val before = rbDir.listFiles { f -> f.isDirectory && f.name.startsWith("rb_") }?.toSet().orEmpty()
        var reopenCalls = 0
        try {
            io {
                BackupRestoreEngine.restoreEncryptedBackup(
                    context = context,
                    source = bak,
                    password = "pass123456".toCharArray(),
                    closeLiveDatabase = { db.close() },
                    reopenLiveDatabase = {
                        reopenCalls++
                        if (reopenCalls > 1) throw java.io.IOException("injected rollback reopen failure")
                        db =
                            Room
                                .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                                .build()
                        db
                    },
                    databaseFile = dbFile,
                    beforeKnowledgeCommitForTest = { throw java.io.IOException("injected") },
                )
            }
            fail("注入异常必须抛出")
        } catch (expected: Exception) {
            // expected
        }
        val report = RestoreReportStore.peekPending(context)
        assertEquals(false, report?.success)
        assertEquals("提交阶段失败必须尝试回滚", true, report?.rollbackAttempted)
        assertEquals("DB 回滚重开失败必须记入 failedSteps", listOf("database"), report?.rollbackFailedSteps)
        assertEquals("回滚未全部成功必须保留回滚副本", true, report?.rollbackBackupRetained)
        val after = rbDir.listFiles { f -> f.isDirectory && f.name.startsWith("rb_") }?.toSet().orEmpty()
        assertTrue("必须保留新的 rb_* 回滚目录供挽救", (after - before).isNotEmpty())
    }
}
