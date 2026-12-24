package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v28 → v29：为 files.size 建立索引，且不改动任何原有数据。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SizeIndexMigrationTest {
    @Test
    fun migration28To29AddsSizeIndexWithoutTouchingRows() {
        val context: Application = ApplicationProvider.getApplicationContext()
        val db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        try {
            val raw = db.openHelper.writableDatabase
            runBlocking {
                db.fileDao().upsert(
                    FileEntity(
                        relativePath = "images/a.jpg",
                        name = "a.jpg",
                        size = 12345L,
                        category = "images",
                        lastModified = 1L,
                        isImage = true,
                        extension = "jpg",
                        contentHash = null,
                    ),
                )
            }
            // 新建的测试库已是 v29 结构；先删掉新索引模拟 v28 老库，再跑迁移
            raw.execSQL("DROP INDEX IF EXISTS `index_files_size`")
            assertTrue("前置：v28 索引应不存在", !indexExists(raw, "index_files_size"))

            val migration = AppDatabase.MIGRATIONS.first { it.startVersion == 28 && it.endVersion == 29 }
            migration.migrate(raw)

            assertTrue("迁移后必须存在 index_files_size", indexExists(raw, "index_files_size"))
            val sizeAfter =
                raw.query("SELECT size FROM files WHERE relativePath='images/a.jpg'").use { c ->
                    c.moveToFirst()
                    c.getLong(0)
                }
            assertEquals("迁移不得改动数据行", 12345L, sizeAfter)
            // 幂等：再跑一次必须无害
            migration.migrate(raw)
            assertTrue(indexExists(raw, "index_files_size"))
        } finally {
            db.close()
        }
    }

    private fun indexExists(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        name: String,
    ): Boolean = db.query("SELECT 1 FROM sqlite_master WHERE type='index' AND name=?", arrayOf(name)).use { it.moveToFirst() }
}
