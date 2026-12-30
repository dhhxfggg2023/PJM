package com.dhhxfggg.pjm

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 用 Room 导出的 schema JSON 建出 9..29 每个中间版本的真实老库，逐条执行 MIGRATIONS 并校验最终列。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoomAllVersionsMigrationTest {
    private val schemasDir =
        listOf(File("schemas/com.dhhxfggg.pjm.data.db.AppDatabase"), File("app/schemas/com.dhhxfggg.pjm.data.db.AppDatabase"))
            .first { it.isDirectory }

    @Test
    fun everyIntermediateVersion9To29MigratesToLatest() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val placeholder = "$" + "{TABLE_NAME}"
        for (from in 9..29) {
            val dbFile = File(context.filesDir, "migration-$from.db")
            dbFile.delete()
            val oldSchema = schemaOf(from).getJSONObject("database")
            val db = openRawDatabase(context, dbFile.absolutePath, from)
            try {
                val entities = oldSchema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val table = entities.getJSONObject(i)
                    val name = table.getString("tableName")
                    db.execSQL(table.getString("createSql").replace(placeholder, name))
                    val indices = table.optJSONArray("indices")
                    if (indices != null) {
                        for (j in 0 until indices.length()) {
                            db.execSQL(indices.getJSONObject(j).getString("createSql").replace(placeholder, name))
                        }
                    }
                }
                for (migration in AppDatabase.MIGRATIONS.filter { it.startVersion >= from }) {
                    try {
                        migration.migrate(db)
                    } catch (e: android.database.sqlite.SQLiteException) {
                        throw IllegalStateException(
                            "v$from 迁移链在 ${migration.startVersion}->${migration.endVersion} 失败: ${e.message}",
                            e,
                        )
                    }
                }
                db.execSQL("PRAGMA user_version = ${AppDatabase.VERSION}")
                val finalEntities = schemaOf(AppDatabase.VERSION).getJSONObject("database").getJSONArray("entities")
                for (i in 0 until finalEntities.length()) {
                    val table = finalEntities.getJSONObject(i)
                    val name = table.getString("tableName")
                    assertTrue("v$from 迁移后缺少表 $name", tableExists(db, name))
                    val columns = tableColumns(db, name)
                    val fields = table.getJSONArray("fields")
                    for (k in 0 until fields.length()) {
                        val col = fields.getJSONObject(k).getString("columnName")
                        assertTrue("v$from 迁移后 $name 缺少列 $col", columns.contains(col))
                    }
                }
            } finally {
                db.close()
            }
        }
    }

    private fun schemaOf(version: Int): JSONObject = JSONObject(File(schemasDir, "$version.json").readText())

    private fun openRawDatabase(
        context: Application,
        path: String,
        version: Int,
    ): SupportSQLiteDatabase {
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(path)
                    .callback(
                        object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(version) {
                            override fun onCreate(db: SupportSQLiteDatabase) = db.execSQL("PRAGMA user_version = $version")

                            override fun onUpgrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build(),
            )
        return helper.writableDatabase
    }

    private fun tableExists(
        db: SupportSQLiteDatabase,
        name: String,
    ): Boolean = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name = ?", arrayOf(name)).use { it.moveToFirst() }

    private fun tableColumns(
        db: SupportSQLiteDatabase,
        name: String,
    ): Set<String> =
        db.query("PRAGMA table_info(`$name`)").use { cursor ->
            val result = mutableSetOf<String>()
            while (cursor.moveToNext()) result.add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
            result
        }

    @Test
    fun migration26To27BackfillsLegacyImagePathIntoAttachments() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dbFile = File(context.filesDir, "migration-attach-26.db")
        dbFile.delete()
        val db = openRawDatabase(context, dbFile.absolutePath, 26)
        val placeholder = "$" + "{TABLE_NAME}"
        try {
            val entities = schemaOf(26).getJSONObject("database").getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val table = entities.getJSONObject(i)
                val name = table.getString("tableName")
                db.execSQL(table.getString("createSql").replace(placeholder, name))
                val indices = table.optJSONArray("indices")
                if (indices != null) {
                    for (j in 0 until indices.length()) {
                        db.execSQL(indices.getJSONObject(j).getString("createSql").replace(placeholder, name))
                    }
                }
            }
            db.execSQL(
                "INSERT INTO chat_sessions (id, title, createdAt, updatedAt, archived, personaId) " +
                    "VALUES ('s1', '会话', 1000, 2000, 0, NULL)",
            )
            db.execSQL(
                "INSERT INTO chat_messages (id, sessionId, role, content, createdAt, source, toolStatus, " +
                    "promptTokens, completionTokens, reasoningTokens, requestRounds, cachedTokens, contextTokens, imagePath) " +
                    "VALUES (42, 's1', 'user', '带图', 3000, 'remote', NULL, 0, 0, 0, 0, 0, 0, 'img_42.png')",
            )
            for (migration in AppDatabase.MIGRATIONS.filter { it.startVersion >= 26 }) migration.migrate(db)
            db.query("SELECT messageId, kind, source, localName, name FROM chat_attachments").use { cursor ->
                assertTrue("历史 imagePath 必须回填成附件行", cursor.moveToFirst())
                assertTrue("messageId 必须与原消息 id 一致", cursor.getLong(0) == 42L)
                assertTrue("kind 非空回填", cursor.getString(1) == "image")
                assertTrue("source 非空回填", cursor.getString(2) == "local")
                assertTrue("localName 指向原图", cursor.getString(3) == "img_42.png")
                assertTrue("name 非空回填", cursor.getString(4).isNotEmpty())
            }
        } finally {
            db.close()
        }
    }
}
