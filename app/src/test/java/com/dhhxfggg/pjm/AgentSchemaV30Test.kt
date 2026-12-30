package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.AgentActionBatchEntity
import com.dhhxfggg.pjm.data.model.AgentActionItemEntity
import com.dhhxfggg.pjm.data.model.AgentAutomationEntity
import com.dhhxfggg.pjm.data.model.AgentJobEntity
import com.dhhxfggg.pjm.data.model.ComicProgressEntity
import com.dhhxfggg.pjm.data.model.FileTagEntity
import com.dhhxfggg.pjm.data.model.TagEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** v30 迁移数据保留 + 软删除/标签/账本/置顶分组闭环回归测试。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AgentSchemaV30Test {
    private val schemasDir = listOf(File("schemas/com.dhhxfggg.pjm.data.db.AppDatabase"), File("app/schemas/com.dhhxfggg.pjm.data.db.AppDatabase")).first { it.isDirectory }

    private fun legacyDb(context: Application): SupportSQLiteDatabase {
        val dir = File(context.filesDir, "databases").apply { mkdirs() }
        val file = File(dir, "legacy-v29-agent.db")
        file.delete()
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(file.absolutePath)
                    .callback(
                        object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(29) {
                            override fun onCreate(db: SupportSQLiteDatabase) = db.execSQL("PRAGMA user_version = 29")

                            override fun onUpgrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build(),
            )
        val db = helper.writableDatabase
        val schema = File(schemasDir, "29.json").readText()
        val placeholder = "$" + "{TABLE_NAME}"
        val entities =
            org.json
                .JSONObject(schema)
                .getJSONObject("database")
                .getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            db.execSQL(e.getString("createSql").replace(placeholder, e.getString("tableName")))
            val idx = e.optJSONArray("indices") ?: continue
            for (j in 0 until idx.length()) db.execSQL(idx.getJSONObject(j).getString("createSql").replace(placeholder, e.getString("tableName")))
        }
        db.execSQL("INSERT INTO files (relativePath,name,size,category,lastModified,isImage,extension,importedAt,importedDay) VALUES ('p/x.jpg','x.jpg',10,'images',100,1,'jpg',100,0)")
        db.execSQL("INSERT INTO chat_sessions (id,title,createdAt,updatedAt,archived) VALUES ('s1','旧会话',1,2,0)")
        return db
    }

    @Test
    fun migration29To30PreservesRowsAndEnablesNewFeatures() =
        runBlocking {
            val context: Application = ApplicationProvider.getApplicationContext()
            legacyDb(context).use {
                it.query("SELECT COUNT(*) FROM files").use { c ->
                    c.moveToFirst()
                    assertEquals("前提：老库必须有 1 行", 1, c.getInt(0))
                }
                it.execSQL("PRAGMA user_version = 29")
            }
            val db =
                Room
                    .databaseBuilder(context, AppDatabase::class.java, File(context.filesDir, "databases/legacy-v29-agent.db").absolutePath)
                    .addMigrations(*AppDatabase.MIGRATIONS)
                    .allowMainThreadQueries()
                    .build()
            try {
                assertEquals(30, db.openHelper.writableDatabase.version)
                val files = db.fileDao().getFilesByCategoryOnce("images")
                assertEquals(1, files.size)
                assertNull(files[0].deletedAt)
                val session = db.chatDao().session("s1")
                assertNotNull(session)
                assertEquals(false, session!!.pinned)
                assertNull(session.groupName)

                // 软删除 → 恢复
                val tagId = db.agentDao().insertTag(TagEntity(name = "壁纸", createdAt = 1))
                db.agentDao().insertFileTags(listOf(FileTagEntity(files[0].id, tagId)))
                assertEquals(listOf(tagId), db.agentDao().tagIdsOf(files[0].id))
                db.fileDao().markDeleted(files[0].relativePath, 500L, "images")
                assertTrue(db.fileDao().getFilesByCategoryOnce("images").isEmpty())
                assertEquals(1, db.agentDao().trashPage(10, 0).size)
                db.agentDao().insertBatch(AgentActionBatchEntity("b1", "chat", "test", "APPLIED", 1))
                db.agentDao().insertItems(listOf(AgentActionItemEntity(batchId = "b1", actionType = "SOFT_DELETE", targetPath = files[0].relativePath, beforeJson = "images", afterJson = null, reversible = true)))
                assertEquals(1, db.agentDao().rollbackBatch("b1"))
                assertEquals(1, db.fileDao().getFilesByCategoryOnce("images").size)
                assertEquals("ROLLED_BACK", db.agentDao().recentBatches(1)[0].status)

                // 会话置顶/分组/搜索
                db.chatDao().setPinned("s1", true)
                db.chatDao().setGroupName("s1", "工作")
                assertTrue(
                    db
                        .chatDao()
                        .sessions()
                        .first()
                        .pinned,
                )
                assertEquals(1, db.chatDao().sessionsByGroup("工作").size)
                assertEquals(1, db.chatDao().searchSessions("旧会话").size)

                // 后台任务自动化与图集进度
                db.agentDao().insertJob(AgentJobEntity("j1", "BATCH_DOWNLOAD", "t", null, "{}", "RUNNING", createdAt = 1, updatedAt = 1))
                db.agentDao().pauseInterruptedJobs(2)
                assertEquals("PAUSED", db.agentDao().recentJobs(1)[0].status)
                db.agentDao().insertAutomation(AgentAutomationEntity("a1", "rule", true, "ON_INGEST", "{}", null, null, createdAt = 1))
                assertEquals(1, db.agentDao().enabledAutomations().size)
                db.comicProgressDao().save(ComicProgressEntity("p/c.zip", 7, "VERTICAL", "LTR", 1))
                assertEquals(7, db.comicProgressDao().get("p/c.zip")!!.pageIndex)
            } finally {
                db.close()
            }
        }
}
