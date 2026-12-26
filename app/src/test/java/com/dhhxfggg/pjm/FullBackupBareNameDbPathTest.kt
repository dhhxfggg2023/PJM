package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.backup.BackupSnapshotCoordinator
import com.dhhxfggg.pjm.domain.backup.BackupSnapshotFormat
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * 全量备份数据库路径回归测试（真机验收抓出的必现 bug）。
 *
 * 生产 AppModule 用裸名 "pjm_app_database" 建库：openHelper.databaseName 原样返回该裸名，
 * 旧代码直接 File(livePath).isFile 在相对 cwd=/ 下判定不存在，导致备份 100% 报
 * 「在线数据库文件不存在：pjm_app_database」。本测试用与生产一致的裸名建库。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FullBackupBareNameDbPathTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private var db: AppDatabase? = null

    @After
    fun tearDown() {
        runCatching { db?.close() }
        val f = context.getDatabasePath("pjm_app_database")
        listOf("", "-wal", "-shm").forEach { File(f.absolutePath + it).delete() }
    }

    @Test
    fun bareNamedProductionDatabaseCanBeSnapshotted() {
        val f = context.getDatabasePath("pjm_app_database")
        listOf("", "-wal", "-shm").forEach { File(f.absolutePath + it).delete() }
        db =
            Room
                .databaseBuilder(context, AppDatabase::class.java, "pjm_app_database")
                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        val out = File(context.getDir("s", 0), "bare_snap_" + System.nanoTime() + ".zip")
        val exec = Executors.newSingleThreadExecutor()
        try {
            val future =
                exec.submit {
                    kotlinx.coroutines.runBlocking {
                        BackupSnapshotCoordinator(context, db!!).writeSnapshot(out)
                    }
                }
            future.get(60, TimeUnit.SECONDS)
        } finally {
            exec.shutdownNow()
        }
        try {
            assertTrue("快照文件必须生成", out.isFile && out.length() > 0L)
            ZipFile(out).use { z ->
                assertTrue("快照必须包含 Room 库", z.getEntry(BackupSnapshotFormat.ROOM_DB_ENTRY) != null)
            }
        } finally {
            out.delete()
        }
    }
}
