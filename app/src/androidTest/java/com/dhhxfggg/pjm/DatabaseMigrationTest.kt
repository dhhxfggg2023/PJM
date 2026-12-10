package com.dhhxfggg.pjm

import androidx.room.migration.AutoMigrationSpec
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.data.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真实迁移测试（核心修复）。
 *
 * 旧实现的 "迁移测试" 是在已经建到目标版本的库上手工执行迁移 SQL —— 同义反复，
 * 既没经过 Room 的迁移链路，也没验证数据保留。这里用 MigrationTestHelper：
 *   1. 按 app/schemas/N.json 真正建出对应版本的老库；
 *   2. 写入一行 files 数据；
 *   3. 跑 AppDatabase.MIGRATIONS，由 Room 校验最终 schema 与目标版本 JSON 完全一致；
 *   4. 断言老数据仍在、新表已建好、废弃表不存在。
 *
 * 需要设备/模拟器（androidTest），CI 至少用 assembleDebugAndroidTest 保证其可编译。
 */
@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {
    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            AppDatabase::class.java,
            emptyList<AutoMigrationSpec>(),
            FrameworkSQLiteOpenHelperFactory(),
        )

    /**
     * 目标版本：直接用 [AppDatabase.VERSION]，不再反射读注解。
     *
     * ### 这里曾经用反射读注解，结果整批测试一条都没跑过
     * 旧实现是
     * `AppDatabase::class.java.getAnnotation(Database::class.java).version`。
     * 但 `@Database` 是 `AnnotationRetention.BINARY`（`RetentionPolicy.CLASS`），
     * **运行期反射读不到** —— `getAnnotation` 返回 null，字段初始化当场 NPE。
     * 于是 6 条迁移测试全都在构造阶段就失败，一条断言都没执行过。
     *
     * 本地只跑 JVM 单测（`testDebugUnitTest`），这些 `androidTest` 碰不到，
     * 直到 CI 的模拟器作业才暴露出来。
     *
     * 现在版本号只有 [AppDatabase.VERSION] 一个来源，注解也用它，
     * 所以「升了版本忘了改测试」这件事不再可能发生。
     */
    private val latestVersion: Int = AppDatabase.VERSION

    @Test
    fun migrate9ToLatest_keepsDataAndAddsAllTables() {
        val dbName = "pjm-migration-test"
        helper.createDatabase(dbName, 9).apply {
            execSQL(
                "INSERT INTO files " +
                    "(id, relativePath, name, size, category, lastModified, isImage, extension, contentHash) " +
                    "VALUES (1, 'images/a.jpg', 'a.jpg', 10, 'images', 1000, 1, 'jpg', NULL)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, latestVersion, true, *AppDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM files").use { cursor ->
            cursor.moveToFirst()
            assertEquals("v9 的 files 数据必须保留", 1, cursor.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM view_history").use { cursor ->
            cursor.moveToFirst()
            assertEquals(0, cursor.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM managed_apps").use { cursor ->
            cursor.moveToFirst()
            assertEquals("新表必须可用", 0, cursor.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM takeover_jobs").use { cursor ->
            cursor.moveToFirst()
            assertEquals("新表必须可用", 0, cursor.getInt(0))
        }
        val legacyTables =
            db.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('novels','chapters','download_tasks')",
            )
        legacyTables.use { cursor ->
            assertEquals("废弃表必须被清掉", 0, cursor.count)
        }
        db.close()
    }

    @Test
    fun migrate10ToLatest_isSafeOnEmptyLegacyDb() {
        val dbName = "pjm-migration-test-10"
        helper.createDatabase(dbName, 10).close()
        val db = helper.runMigrationsAndValidate(dbName, latestVersion, true, *AppDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM files").use { cursor ->
            cursor.moveToFirst()
            assertEquals(0, cursor.getInt(0))
        }
        db.close()
    }

    /**
     * v11 → v12 单独一条：证明接管功能的迁移只加表、不动 files / view_history。
     */
    @Test
    fun migrate11ToLatest_keepsFilesAndAddsTakeoverTables() {
        val dbName = "pjm-migration-test-11"
        helper.createDatabase(dbName, 11).apply {
            execSQL(
                "INSERT INTO files " +
                    "(id, relativePath, name, size, category, lastModified, isImage, extension, contentHash) " +
                    "VALUES (7, 'videos/b.mp4', 'b.mp4', 20, 'videos', 2000, 0, 'mp4', NULL)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(dbName, latestVersion, true, *AppDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM files WHERE id = 7").use { cursor ->
            cursor.moveToFirst()
            assertEquals(1, cursor.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM managed_apps").use { cursor ->
            cursor.moveToFirst()
            assertEquals(0, cursor.getInt(0))
        }
        db.close()
    }

    /**
     * v15 → v16 单独一条：新增 importedDay 列与索引，历史行按本地时区回填。
     */
    @Test
    fun migrate15To16_backfillsImportedDayAndKeepsRows() {
        val dbName = "pjm-migration-test-15"
        helper.createDatabase(dbName, 15).apply {
            // 用跨天的真实时间戳（UTC 2021-01-02 12:00:00），本地时区下 epochDay 必为非零，
            // 否则 4000ms 的 epochDay 恰好等于列默认值 0，断言无法验证回填是否真的执行。
            val importedAt = 1609588800000L
            execSQL(
                "INSERT INTO files " +
                    "(id, relativePath, name, size, category, lastModified, isImage, extension, contentHash, importedAt) " +
                    "VALUES (4, 'images/d.jpg', 'd.jpg', 40, 'images', $importedAt, 1, 'jpg', NULL, $importedAt)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, latestVersion, true, *AppDatabase.MIGRATIONS)
        assertTrue("importedDay 索引必须建好", indexExists(db, "index_files_importedDay"))
        db.query("SELECT importedDay FROM files WHERE id = 4").use { cursor ->
            cursor.moveToFirst()
            val expectedDay =
                java.util.TimeZone.getDefault().getOffset(1609588800000L).let { offset ->
                    Math.floorDiv(1609588800000L + offset, 86_400_000L).toInt()
                }
            assertEquals("v15 的行必须保留且 importedDay 必须按本地时区回填", expectedDay, cursor.getInt(0))
        }
        db.close()
    }

    /**
     * v14 → v15 单独一条：只新增两个索引，数据一行都不能动。
     */
    @Test
    fun migrate14To15_addsIndicesAndKeepsRows() {
        val dbName = "pjm-migration-test-14"
        helper.createDatabase(dbName, 14).apply {
            execSQL(
                "INSERT INTO files " +
                    "(id, relativePath, name, size, category, lastModified, isImage, extension, contentHash, importedAt) " +
                    "VALUES (3, 'images/c.jpg', 'c.jpg', 30, 'images', 3000, 1, 'jpg', NULL, 4000)",
            )
            execSQL(
                "INSERT INTO takeover_jobs (uri, status, createdAt) " +
                    "VALUES ('content://media/1', 'imported', 5000)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, latestVersion, true, *AppDatabase.MIGRATIONS)
        assertTrue("files(category, id) 索引必须建好", indexExists(db, "index_files_category_id"))
        assertTrue("takeover_jobs(status) 索引必须建好", indexExists(db, "index_takeover_jobs_status"))
        db.query("SELECT COUNT(*) FROM files WHERE id = 3 AND importedAt = 4000").use { cursor ->
            cursor.moveToFirst()
            assertEquals("v14 的 files 数据必须保留", 1, cursor.getInt(0))
        }
        db.query("SELECT createdAt FROM takeover_jobs WHERE uri = 'content://media/1'").use { cursor ->
            cursor.moveToFirst()
            assertEquals("createdAt 不能被迁移刷新", 5000L, cursor.getLong(0))
        }
        db.close()
    }

    /**
     * v16 → v17 单独一条：接管账本补上文件身份两列（大小 + 修改时间），数据一行都不能动。
     *
     * 这条迁移的意义是「让账本能区分同名的新文件」：
     * 此前账本主键只是路径，用户删掉原图后存同名新图，旧行会让自愈逻辑把它直接删掉。
     * 老行这两列是 0（身份未知），迁移不猜它们 —— 猜错比不知道更危险。
     */
    @Test
    fun migrate16To17_addsTakeoverIdentityColumnsAndKeepsRows() {
        val dbName = "pjm-migration-test-16"
        helper.createDatabase(dbName, 16).apply {
            execSQL(
                "INSERT INTO takeover_jobs (uri, status, createdAt) " +
                    "VALUES ('file:///storage/emulated/0/DCIM/a.jpg', 'delete_failed', 6000)",
            )
            execSQL(
                "INSERT INTO files " +
                    "(id, relativePath, name, size, category, lastModified, isImage, extension, contentHash, importedAt, importedDay) " +
                    "VALUES (9, 'images/e.jpg', 'e.jpg', 50, 'images', 5000, 1, 'jpg', NULL, 5000, 0)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, latestVersion, true, *AppDatabase.MIGRATIONS)
        // 新列必须存在且默认为 0（身份未知）
        db.query("SELECT size, lastModified FROM takeover_jobs WHERE uri = 'file:///storage/emulated/0/DCIM/a.jpg'").use { cursor ->
            cursor.moveToFirst()
            assertEquals("size 列必须存在且默认为 0", 0L, cursor.getLong(0))
            assertEquals("lastModified 列必须存在且默认为 0", 0L, cursor.getLong(1))
        }
        // createdAt 不能被迁移刷新：它是 7 天清理的判据
        db.query("SELECT createdAt FROM takeover_jobs WHERE uri = 'file:///storage/emulated/0/DCIM/a.jpg'").use { cursor ->
            cursor.moveToFirst()
            assertEquals("createdAt 不能被迁移刷新", 6000L, cursor.getLong(0))
        }
        // files 表一行都不能动
        db.query("SELECT COUNT(*) FROM files WHERE id = 9").use { cursor ->
            cursor.moveToFirst()
            assertEquals("v16 的 files 数据必须保留", 1, cursor.getInt(0))
        }
        db.close()
    }

    /**
     * v25 → v26 单独一条：聊天消息新增 `toolStatus` 列，老行必须原样保留。
     *
     * `toolStatus` 记的是工具调用的结局（成功 / 被闸门拒绝 / 执行出错）。
     * 老行没有这个信息，迁移后必须是 NULL —— 不能猜成「成功」，
     * 否则历史记录里会凭空多出一批「已执行」，用户会以为那几次调用真的做过了事。
     */
    @Test
    fun migrate25To26_addsToolStatusAndKeepsRows() {
        val dbName = "pjm-migration-test-25"
        helper.createDatabase(dbName, 25).apply {
            execSQL(
                "INSERT INTO chat_sessions " +
                    "(id, title, createdAt, updatedAt, archived, personaId) " +
                    "VALUES ('s1', '会话', 1000, 2000, 0, NULL)",
            )
            execSQL(
                "INSERT INTO chat_messages " +
                    "(sessionId, role, content, createdAt, source, toolName, toolCallId, " +
                    "reasoning, promptTokens, completionTokens, reasoningTokens, " +
                    "requestRounds, cachedTokens, contextTokens, imagePath) " +
                    "VALUES ('s1', 'tool', '回执正文', 3000, 'remote', 'read_app_log', 'call_1', " +
                    "NULL, 0, 0, 0, 0, 0, 0, NULL)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, latestVersion, true, *AppDatabase.MIGRATIONS)
        db.query("SELECT toolStatus, toolName, content FROM chat_messages WHERE toolCallId = 'call_1'").use { cursor ->
            cursor.moveToFirst()
            assertTrue("toolStatus 列必须存在", cursor.getColumnIndexOrThrow("toolStatus") >= 0)
            assertEquals("老行的 toolStatus 必须是 NULL（历史数据没有这个信息）", null, cursor.getString(0))
            assertEquals("toolName 不能被迁移改动", "read_app_log", cursor.getString(1))
            assertEquals("正文不能被迁移改动", "回执正文", cursor.getString(2))
        }
        db.close()
    }

    /**
     * v8 → v9 → 最新：换主键的迁移，数据必须一行不少。
     *
     * ### 为什么这条要单独测
     *
     * 迁移链原本从 9→10 开始，v8 及更早的库没有对应路径 ——
     * Room 找不到迁移就抛异常，应用启动即崩。
     *
     * v8 之前没有 schema JSON（那时靠 destructive migration），
     * 所以这条测试**手工造一个 v8 的库**：主键是 `relativePath`，
     * 索引是 `category` 与 `name`。
     */
    @Test
    fun migrate8ToLatest_replacesPrimaryKeyAndKeepsRows() {
        val dbName = "pjm-migration-test-8"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(dbName)
        // 手工造 v8 的库：主键是 relativePath，索引是 category 与 name
        val legacy =
            androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(dbName)
                    .callback(
                        object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                                db.execSQL(
                                    "CREATE TABLE IF NOT EXISTS `files` (" +
                                        "`relativePath` TEXT NOT NULL, " +
                                        "`name` TEXT NOT NULL, " +
                                        "`size` INTEGER NOT NULL, " +
                                        "`category` TEXT NOT NULL, " +
                                        "`lastModified` INTEGER NOT NULL, " +
                                        "`isImage` INTEGER NOT NULL, " +
                                        "`extension` TEXT NOT NULL, " +
                                        "`contentHash` TEXT, " +
                                        "PRIMARY KEY(`relativePath`))",
                                )
                                db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_category` ON `files` (`category`)")
                                db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_name` ON `files` (`name`)")
                            }

                            override fun onUpgrade(
                                db: androidx.sqlite.db.SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build(),
            )
        legacy.writableDatabase.execSQL(
            "INSERT INTO files " +
                "(relativePath, name, size, category, lastModified, isImage, extension, contentHash) " +
                "VALUES ('images/old.jpg', 'old.jpg', 12, 'images', 1234, 1, 'jpg', NULL)",
        )
        legacy.writableDatabase.execSQL(
            "INSERT INTO files " +
                "(relativePath, name, size, category, lastModified, isImage, extension, contentHash) " +
                "VALUES ('videos/old.mp4', 'old.mp4', 34, 'videos', 5678, 0, 'mp4', 'abc')",
        )
        // 关键：把 user_version 设成 8 —— Room 用它判断库处于哪个版本。
        // SupportSQLiteOpenHelper 的 onCreate 建完库时 user_version 是 1，
        // 不改的话 Room 会去找「1 → 26」的迁移路径。
        legacy.writableDatabase.execSQL("PRAGMA user_version = 8")
        legacy.close()

        val db = helper.runMigrationsAndValidate(dbName, latestVersion, true, *AppDatabase.MIGRATIONS)
        // 数据一行都不能少
        db.query("SELECT COUNT(*) FROM files").use { cursor ->
            cursor.moveToFirst()
            assertEquals("v8 的文件必须全部保留", 2, cursor.getInt(0))
        }
        // 主键换成了自增 id，relativePath 仍在
        db.query("SELECT id, relativePath, contentHash FROM files WHERE relativePath = 'videos/old.mp4'").use { cursor ->
            cursor.moveToFirst()
            assertTrue("换主键后 id 必须存在", cursor.getLong(0) > 0)
            assertEquals("abc", cursor.getString(2))
        }
        // 新索引必须在
        assertTrue("relativePath 索引必须建好", indexExists(db, "index_files_relativePath"))
        assertTrue("contentHash 索引必须建好", indexExists(db, "index_files_contentHash"))
        assertTrue("lastModified 索引必须建好", indexExists(db, "index_files_lastModified"))
        // 旧的 name 索引不该留着
        assertTrue("旧的 name 索引必须被清掉", !indexExists(db, "index_files_name"))
        db.close()
    }

    private fun indexExists(
        db: SupportSQLiteDatabase,
        name: String,
    ): Boolean {
        val sql = "SELECT name FROM sqlite_master WHERE type='index' AND name = ?"
        return db.query(sql, arrayOf(name)).use { it.moveToFirst() }
    }
}
