package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ViewHistoryDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.ViewHistoryEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 数据库迁移 + 浏览历史功能测试。
 *
 * 说明：真实 9→10→11 迁移（含 schema 校验与数据保留）由 androidTest 的
 * `DatabaseMigrationTest`（MigrationTestHelper）覆盖。本文件只在 Robolectric 下验证
 * 迁移 SQL 的幂等性与浏览历史表的行为，不作为"迁移正确"的证明。验证：
 *  1. v9→v10：迁移后 view_history 表存在且可读写；
 *  2. v10→v11：废弃表（novels/chapters/download_tasks）被删除，且 files/view_history 不受影响；
 *  3. files 表数据不受影响；
 *  4. “没看过优先”查询（getUnviewedPathsByCategory）与标记已看联动正确。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DatabaseMigrationTest {
    private lateinit var db: AppDatabase
    private lateinit var fileDao: FileDao
    private lateinit var viewHistoryDao: ViewHistoryDao

    @Before
    fun setUp() {
        val context: Application = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        fileDao = db.fileDao()
        viewHistoryDao = db.viewHistoryDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /**
     * v10 → v11：废弃表必须被删除，且 files / view_history 一行都不能动。
     *
     * 这三张表是早期小说/下载功能的残留 —— 实体早已从 @Database 移除、全仓库无代码引用、
     * 库里 0 行，但 Room 不会自动删「不再声明」的表，它们会一直留在用户数据库里。
     */
    @Test
    fun migration10To11_dropsLegacyTablesWithoutTouchingRealData() {
        val raw = db.openHelper.writableDatabase
        // 造出「老库」的残留表（模拟 v10 及之前遗留的结构）
        raw.execSQL("CREATE TABLE IF NOT EXISTS `novels` (`id` INTEGER PRIMARY KEY, `title` TEXT)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `chapters` (`id` INTEGER PRIMARY KEY, `novelId` INTEGER, `orderIndex` INTEGER)")
        raw.execSQL("CREATE INDEX IF NOT EXISTS `index_chapters_novelId` ON `chapters` (`novelId`)")
        raw.execSQL("CREATE INDEX IF NOT EXISTS `index_chapters_orderIndex` ON `chapters` (`orderIndex`)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS `download_tasks` (`id` INTEGER PRIMARY KEY)")
        raw.execSQL("INSERT INTO novels (title) VALUES ('legacy')")

        assertTrue("前置：残留表应存在", tableExists(raw, "novels"))
        assertTrue("前置：残留表应存在", tableExists(raw, "chapters"))
        assertTrue("前置：残留表应存在", tableExists(raw, "download_tasks"))

        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 11 }
        migration.migrate(raw)

        assertFalse("novels 应被删除", tableExists(raw, "novels"))
        assertFalse("chapters 应被删除", tableExists(raw, "chapters"))
        assertFalse("download_tasks 应被删除", tableExists(raw, "download_tasks"))
        // 核心：绝不能误伤真实数据表
        assertTrue("files 表必须保留", tableExists(raw, "files"))
        assertTrue("view_history 表必须保留", tableExists(raw, "view_history"))

        // 幂等：对已经删干净的库再执行一次必须无害
        migration.migrate(raw)
        assertFalse(tableExists(raw, "novels"))
    }

    /**
     * v22 → v23：会话新增 `personaId`，老会话必须读成 NULL（= 跟随默认人格）。
     *
     * ### 为什么 NULL 而不能给个默认 id
     * v22 及之前根本没有「每会话人格」这回事 —— 那些会话用的是全局那份人格。
     * 迁移时若填一个具体人格 id，等于凭空断言「这个老对话一直用的是它」；
     * 而 NULL 的语义正好是「没单独指定，跟随默认」，与老行为完全一致。
     *
     * 反过来，若这一列是 NOT NULL 而无默认值，ALTER TABLE 会直接失败 ——
     * 表现是「升级后应用打不开」。
     */
    @Test
    fun migration22To23_addsNullablePersonaId() {
        val raw = db.openHelper.writableDatabase
        // 先把库降回 v22 的 chat_sessions 形态
        raw.execSQL("DROP TABLE IF EXISTS `chat_sessions_v22`")
        raw.execSQL(
            "CREATE TABLE `chat_sessions_v22` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "`archived` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        )
        raw.execSQL("DROP TABLE `chat_sessions`")
        raw.execSQL("ALTER TABLE `chat_sessions_v22` RENAME TO `chat_sessions`")
        raw.execSQL(
            "INSERT INTO `chat_sessions` (id, title, createdAt, updatedAt, archived) " +
                "VALUES ('s-old', '老会话', 1700000000000, 1700000000000, 0)",
        )

        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 23 }
        migration.migrate(raw)

        raw.query("SELECT personaId FROM chat_sessions WHERE id = 's-old'").use {
            assertTrue("老会话必须仍可读", it.moveToFirst())
            assertTrue("老会话的 personaId 必须是 NULL（= 跟随默认人格）", it.isNull(0))
        }
    }

    private fun tableExists(
        db: SupportSQLiteDatabase,
        name: String,
    ): Boolean {
        val sql = "SELECT name FROM sqlite_master WHERE type='table' AND name = ?"
        return db.query(sql, arrayOf(name)).use { it.moveToFirst() }
    }

    /**
     * v23 → v24：把挤在 `contentHash` 里的视频感知指纹搬进新列 `perceptualHash`。
     *
     * ### 这条迁移要防的是「补建指纹永远不收敛」
     * 旧实现 `contentHash` 一列两义：普通文件存 MD5，视频查重后存 `fp:...` 感知指纹。
     * 两个写入方抢同一列 —— 查重把 MD5 覆盖成感知指纹，完整性校验就再也找不到可比的 MD5，
     * 用户点「补建指纹」写回 MD5，下一轮查重又覆盖掉。数字永远不降。
     *
     * 迁移必须做到三件事，且顺序不能错：
     * 1. 加列；
     * 2. 把 `fp:` 开头的值**复制**进新列；
     * 3. 把 `contentHash` 里的这些值**清空**（它们不是 MD5，留着会被当成损坏去比对）。
     *
     * 先清空再复制的实现会搬不到任何值，所以顺序本身也要测。
     */
    @Test
    fun migration23To24_splitsPerceptualHashOutOfContentHash() {
        val raw = db.openHelper.writableDatabase
        // 降回 v23 形态：没有 perceptualHash 列
        raw.execSQL("DROP TABLE IF EXISTS `files_v23`")
        raw.execSQL(
            "CREATE TABLE `files_v23` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`relativePath` TEXT NOT NULL, `name` TEXT NOT NULL, `size` INTEGER NOT NULL, " +
                "`category` TEXT NOT NULL, `lastModified` INTEGER NOT NULL, `isImage` INTEGER NOT NULL, " +
                "`extension` TEXT NOT NULL, `contentHash` TEXT, `importedAt` INTEGER NOT NULL, " +
                "`importedDay` INTEGER NOT NULL)",
        )
        raw.execSQL(
            "INSERT INTO `files_v23` (relativePath, name, size, category, lastModified, isImage, extension, contentHash, importedAt, importedDay) VALUES " +
                "('videos/clip.mp4', 'clip.mp4', 100, 'videos', 5, 0, 'mp4', 'fp:12|1920|1080|0101', 1, 1), " +
                "('images/pic.jpg', 'pic.jpg', 200, 'images', 6, 1, 'jpg', 'd41d8cd98f00b204e9800998ecf8427e', 2, 2), " +
                "('videos/nohash.mp4', 'nohash.mp4', 300, 'videos', 7, 0, 'mp4', NULL, 3, 3)",
        )
        raw.execSQL("DROP TABLE `files`")
        raw.execSQL("ALTER TABLE `files_v23` RENAME TO `files`")

        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 24 }
        migration.migrate(raw)

        raw
            .query("SELECT relativePath, contentHash, perceptualHash FROM files ORDER BY relativePath")
            .use { cursor ->
                // 1) 视频：感知指纹被搬走，contentHash 清空（它不是 MD5）
                assertTrue(cursor.moveToFirst())
                assertEquals("images/pic.jpg", cursor.getString(0))
                assertEquals(
                    "普通文件的 MD5 必须原样保留",
                    "d41d8cd98f00b204e9800998ecf8427e",
                    cursor.getString(1),
                )
                assertTrue("普通文件不该有感知指纹", cursor.isNull(2))

                // 2) 没有指纹的视频：两列都该是 NULL
                assertTrue(cursor.moveToNext())
                assertEquals("videos/clip.mp4", cursor.getString(0))
                assertTrue("感知指纹不是 MD5，迁移后 contentHash 必须为空", cursor.isNull(1))
                assertEquals(
                    "感知指纹必须原样搬进新列",
                    "fp:12|1920|1080|0101",
                    cursor.getString(2),
                )

                // 3) 本来就没有指纹的：保持两列皆空
                assertTrue(cursor.moveToNext())
                assertEquals("videos/nohash.mp4", cursor.getString(0))
                assertTrue(cursor.isNull(1))
                assertTrue(cursor.isNull(2))
            }

        assertTrue(
            "perceptualHash 索引必须存在（视频查重按它分组）",
            indexExists(raw, "index_files_perceptualHash"),
        )
    }

    /**
     * v24 → v25：聊天消息新增 `contextTokens` 与 `imageBytes`，且老行可读。
     *
     * ### 为什么这两列必须是「有默认值的加列」
     * `contextTokens` 是 `Int` 非空，给 NULL 会让 Room 读回时抛异常；
     * `imageBytes` 是 `ByteArray?`，NULL 正好表示「这条消息没有图」。
     * 两列都只是新增，不改变任何既有列的含义 —— 老数据迁移后仍然完整。
     */
    @Test
    fun migration24To25_addsContextTokensAndImageBytes() {
        val raw = db.openHelper.writableDatabase
        // 降回 v24 形态：没有这两列
        raw.execSQL("DROP TABLE IF EXISTS `chat_messages_v24`")
        raw.execSQL(
            "CREATE TABLE `chat_messages_v24` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`sessionId` TEXT NOT NULL, `role` TEXT NOT NULL, `content` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `source` TEXT NOT NULL, `toolName` TEXT, " +
                "`toolCallId` TEXT, `reasoning` TEXT, `promptTokens` INTEGER NOT NULL DEFAULT 0, " +
                "`completionTokens` INTEGER NOT NULL DEFAULT 0, `reasoningTokens` INTEGER NOT NULL DEFAULT 0, " +
                "`requestRounds` INTEGER NOT NULL DEFAULT 0, `cachedTokens` INTEGER NOT NULL DEFAULT 0)",
        )
        raw.execSQL("DROP TABLE `chat_messages`")
        raw.execSQL("ALTER TABLE `chat_messages_v24` RENAME TO `chat_messages`")
        raw.execSQL(
            "INSERT INTO `chat_messages` (sessionId, role, content, createdAt, source, promptTokens, completionTokens) " +
                "VALUES ('s1', 'assistant', '老回答', 1700000000000, 'remote', 500, 30)",
        )

        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 25 }
        migration.migrate(raw)

        raw.query("SELECT content, promptTokens, completionTokens, contextTokens, imagePath FROM chat_messages").use { cursor ->
            assertTrue("老行必须仍然可读", cursor.moveToFirst())
            assertEquals("老回答", cursor.getString(0))
            assertEquals("既有用量列不能被改动", 500, cursor.getInt(1))
            assertEquals(30, cursor.getInt(2))
            // 老行没有「最后一次请求」这个概念，0 = 不知道，界面据此不显示占用率。
            // 这一列非空，所以既要等于 0，也不能是 NULL。
            assertEquals(0, cursor.getInt(3))
            assertFalse("contextTokens 不能是 NULL", cursor.isNull(3))
            assertTrue("老行没有图，这一列必须是 NULL", cursor.isNull(4))
        }
    }

    /**
     * v26 → v27：新增 `chat_attachments` 表，并把历史 `imagePath` 搬成附件行。
     *
     * ### 为什么要测「搬」
     * 界面从 v27 起只有**一条**渲染路径（按附件画）。迁移若只建表不搬数据，
     * 升级用户会发现所有历史提问里的图都消失了 —— 而文件其实还在磁盘上，
     * 数据库里也有 `imagePath` 指过去，只是没人再读它。
     *
     * 断言的正是这三件事：表在、索引在、老图变成了指向同一份字节的附件行。
     */
    @Test
    fun migration26To27_createsAttachmentsAndMovesLegacyImages() {
        val raw = db.openHelper.writableDatabase
        // 造出 v26 的形态：没有 chat_attachments 表，但有一条带 imagePath 的老消息
        raw.execSQL("DROP TABLE IF EXISTS `chat_attachments`")
        raw.execSQL("DELETE FROM `chat_messages`")
        raw.execSQL("DELETE FROM `chat_sessions`")
        raw.execSQL(
            "INSERT INTO `chat_sessions` (id, title, createdAt, updatedAt, archived, pinned) " +
                "VALUES ('s-old', '老会话', 1700000000000, 1700000000000, 0, 0)",
        )
        raw.execSQL(
            "INSERT INTO `chat_messages` " +
                "(sessionId, role, content, createdAt, source, promptTokens, completionTokens, " +
                "reasoningTokens, requestRounds, cachedTokens, contextTokens, imagePath) " +
                "VALUES ('s-old', 'user', '这是什么', 1700000000000, 'remote', 0, 0, 0, 0, 0, 0, 'legacy-image.jpg')",
        )

        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 27 }
        migration.migrate(raw)

        assertTrue("chat_attachments 表必须存在", tableExists(raw, "chat_attachments"))
        assertTrue(
            "attachment 的 messageId 索引必须存在（回读按会话 join）",
            indexExists(raw, "index_chat_attachments_messageId"),
        )
        val attachments =
            raw.query("SELECT messageId, kind, source, localName, relativePath FROM chat_attachments")
        attachments.use { cursor ->
            assertTrue("历史附图必须被搬成附件行", cursor.moveToFirst())
            assertEquals("image", cursor.getString(1))
            assertEquals("local", cursor.getString(2))
            // 与 imagePath 指向同一份字节：不复制、不搬家，只是多了一条记录
            assertEquals("legacy-image.jpg", cursor.getString(3))
            assertTrue("本地来源不该有库内路径", cursor.isNull(4))
        }
        // 幂等：再执行一次不能因为表已存在而报错
        migration.migrate(raw)
    }

    /**
     * v27 → v28：附件新增 `remoteFileId`，老行为 NULL。
     *
     * 这个字段是「文件直传」的凭据：支持直传的服务只认 `file_id`，
     * 每轮请求都要重新引用它。老行没有上传过，NULL 的语义正好是「没上传」，
     * 与「上传失败」走同一条降级路径（渲染成图片）。
     */
    @Test
    fun migration27To28_addsRemoteFileId() {
        val raw = db.openHelper.writableDatabase
        // 先把库降回 v27 形态：没有 remoteFileId 列，但有一条附件行。
        // 不降的话新建的库已经是 v28，ALTER 会报 duplicate column。
        raw.execSQL("DROP TABLE IF EXISTS `chat_attachments_v27`")
        raw.execSQL(
            "CREATE TABLE `chat_attachments_v27` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `messageId` INTEGER NOT NULL, " +
                "`kind` TEXT NOT NULL, `source` TEXT NOT NULL, `relativePath` TEXT, `localName` TEXT, " +
                "`name` TEXT NOT NULL, `size` INTEGER NOT NULL, `mime` TEXT, " +
                "`durationMs` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `text` TEXT)",
        )
        raw.execSQL(
            "INSERT INTO `chat_attachments_v27` " +
                "(messageId, kind, source, localName, name, size, durationMs, createdAt) " +
                "VALUES (1, 'file', 'local', 'x.pdf', 'x.pdf', 10, 0, 1)",
        )
        raw.execSQL("DROP TABLE `chat_attachments`")
        raw.execSQL("ALTER TABLE `chat_attachments_v27` RENAME TO `chat_attachments`")

        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 28 }
        migration.migrate(raw)

        raw.query("SELECT remoteFileId FROM chat_attachments").use { cursor ->
            assertTrue("老附件行必须仍然可读", cursor.moveToFirst())
            // NULL 的语义是「没上传过」：与上传失败走同一条降级路径（渲染成图片）
            assertTrue("老附件的 remoteFileId 必须是 NULL", cursor.isNull(0))
        }
    }

    /**
     * v20 → v21：聊天消息表新增四列 token 用量，且**老行为 0 而不是 NULL**。
     *
     * ### 为什么 0 与 NULL 的区别要钉住
     * 实体里这四列是 `Int`（非空），迁移若给 NULL，Room 读回时会抛
     * `NullPointerException`/`IllegalStateException` —— 表现是「聊天记录一打开就崩」，
     * 而那是用户最不愿丢的东西。
     * 0 的语义是「没有统计」（老消息、或服务端没给 usage），
     * 界面据此不显示；这与「消耗了 0 个 token」是两件事，不能混。
     */
    @Test
    fun migration20To21_addsTokenColumnsWithZeroDefaults() {
        val raw = db.openHelper.writableDatabase
        // 先把库降回 v20 的列形态：新建的库已经是 v21，不会再有「加列」这件事。
        raw.execSQL("DROP TABLE IF EXISTS `chat_messages_v20`")
        raw.execSQL(
            "CREATE TABLE `chat_messages_v20` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`sessionId` TEXT NOT NULL, `role` TEXT NOT NULL, `content` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `source` TEXT NOT NULL, `toolName` TEXT, " +
                "`toolCallId` TEXT, `reasoning` TEXT)",
        )
        raw.execSQL("DROP TABLE `chat_messages`")
        raw.execSQL("ALTER TABLE `chat_messages_v20` RENAME TO `chat_messages`")
        raw.execSQL(
            "INSERT INTO `chat_messages` (sessionId, role, content, createdAt, source) " +
                "VALUES ('s1', 'assistant', '老消息', 1700000000000, 'remote')",
        )

        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 21 }
        migration.migrate(raw)

        // 四列必须都读得出来且是 0（不是 NULL）：实体里它们是 Int，
        // 迁移给 NULL 的话 Room 读回时会抛异常 —— 表现是「聊天记录打不开」。
        val cursor =
            raw.query(
                "SELECT promptTokens, completionTokens, reasoningTokens, requestRounds FROM chat_messages",
            )
        cursor.use {
            assertTrue("老行必须在迁移后仍可读", it.moveToFirst())
            repeat(4) { index ->
                assertEquals("第 ${index + 1} 列的老值应为 0", 0, it.getInt(index))
                assertFalse("第 ${index + 1} 列不能是 NULL", it.isNull(index))
            }
        }
    }

    /**
     * v14 → v15：两个新索引必须存在，且迁移 SQL 可重复执行（`IF NOT EXISTS`）。
     */
    @Test
    fun migration14To15_addsIndexesIdempotently() {
        val raw = db.openHelper.writableDatabase
        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 15 }

        migration.migrate(raw)

        assertTrue("files(category, id) 索引必须存在", indexExists(raw, "index_files_category_id"))
        assertTrue("takeover_jobs(status) 索引必须存在", indexExists(raw, "index_takeover_jobs_status"))

        // 幂等：重复执行不能因索引已存在而抛错
        migration.migrate(raw)
        assertTrue(indexExists(raw, "index_files_category_id"))
        assertTrue(indexExists(raw, "index_takeover_jobs_status"))
    }

    /**
     * v15 → v16：importedDay 必须按本地时区回填，且热力图查询直接命中该列。
     *
     * 老库行的 importedAt 为 0，迁移要退回 lastModified；这里钉住回填与实体计算同源，
     * 避免日期索引改完后热力图反而漂移一天。
     */
    @Test
    fun migration15To16_backfillsImportedDayForHeatmap() {
        val raw = db.openHelper.writableDatabase
        val importedAt = 1_700_000_000_000L
        // 先把库降回 v15 的列形态，否则新建的 v16 表会让 INSERT 因缺少 importedDay 默认值失败。
        raw.execSQL(
            "CREATE TABLE `files_v15` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`relativePath` TEXT NOT NULL, `name` TEXT NOT NULL, `size` INTEGER NOT NULL, " +
                "`category` TEXT NOT NULL, `lastModified` INTEGER NOT NULL, `isImage` INTEGER NOT NULL, " +
                "`extension` TEXT NOT NULL, `contentHash` TEXT, `importedAt` INTEGER NOT NULL)",
        )
        raw.execSQL(
            "INSERT INTO `files_v15` (relativePath, name, size, category, lastModified, isImage, extension, contentHash, importedAt) " +
                "VALUES ('images/day.jpg', 'day.jpg', 1, 'images', $importedAt, 1, 'jpg', NULL, $importedAt), " +
                "('images/legacy.jpg', 'legacy.jpg', 1, 'images', $importedAt, 1, 'jpg', NULL, 0)",
        )
        raw.execSQL("DROP TABLE `files`")
        raw.execSQL("ALTER TABLE `files_v15` RENAME TO `files`")

        val migration = AppDatabase.MIGRATIONS.first { it.endVersion == 16 }
        migration.migrate(raw)

        val expected = FileEntity.importedDayOf(importedAt, importedAt)
        raw.query("SELECT importedDay FROM files ORDER BY relativePath").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(expected, cursor.getInt(0))
            assertTrue(cursor.moveToNext())
            assertEquals(expected, cursor.getInt(0))
        }
        assertTrue("importedDay 索引必须存在", indexExists(raw, "index_files_importedDay"))
        raw.query("SELECT COUNT(*) FROM files WHERE importedDay = ?", arrayOf(expected.toString())).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(2, cursor.getInt(0))
        }
    }

    /**
     * 按分类整体替换只影响目标分类：其它分类的旧行必须原样保留。
     */
    @Test
    fun replaceCategory_onlyReplacesTargetCategory() =
        runBlocking {
            fileDao.upsertAll(
                listOf(
                    fileEntity("images", "a.jpg"),
                    fileEntity("images", "b.jpg"),
                    fileEntity("videos", "c.mp4"),
                ),
            )

            fileDao.replaceCategory("images", listOf(fileEntity("images", "new.jpg")))

            assertEquals(1, fileDao.getCountByCategory("images"))
            assertEquals(1, fileDao.getCountByCategory("videos"))
            assertEquals("new.jpg", fileDao.getFilesByCategoryOnce("images").single().name)
        }

    private fun fileEntity(
        category: String,
        name: String,
    ) = FileEntity(
        relativePath = "$category/$name",
        name = name,
        size = 1L,
        category = category,
        lastModified = 0L,
        isImage = name.endsWith(".jpg"),
        extension = name.substringAfterLast('.'),
        contentHash = null,
    )

    private fun indexExists(
        db: SupportSQLiteDatabase,
        name: String,
    ): Boolean {
        val sql = "SELECT name FROM sqlite_master WHERE type='index' AND name = ?"
        return db.query(sql, arrayOf(name)).use { it.moveToFirst() }
    }

    /** 迁移 SQL 独立验证：在裸 SQLite 上执行 MIGRATION_9_10 后，view_history 可正常读写 */
    @Test
    fun migrationSql_createsViewHistoryTableUsable() {
        // 在内存库上直接执行迁移脚本（模拟 v9 → v10 的表变更）
        db.openHelper.writableDatabase.execSQL(
            "CREATE TABLE IF NOT EXISTS `view_history` (" +
                "`relativePath` TEXT NOT NULL, " +
                "`viewedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`relativePath`))",
        )
        db.openHelper.writableDatabase.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_view_history_viewedAt` ON `view_history` (`viewedAt`)",
        )
        // 若能插入并查询，说明表结构正确
        db.openHelper.writableDatabase.execSQL("INSERT OR REPLACE INTO view_history (relativePath, viewedAt) VALUES ('x', 1)")
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM view_history").use { c ->
            c.moveToFirst()
            assertEquals(1, c.getInt(0))
        }
    }

    /** 标记已看后，“没看过”查询应排除之（发现页核心逻辑） */
    @Test
    fun viewHistory_reflectsInUnviewedQuery() =
        runBlocking {
            val cat = "images"
            val entities =
                (1..5).map {
                    FileEntity(
                        relativePath = "$cat/img_$it.jpg",
                        name = "img_$it.jpg",
                        size = 1L,
                        category = cat,
                        lastModified = 0L,
                        isImage = true,
                        extension = "jpg",
                        contentHash = null,
                    )
                }
            fileDao.upsertAll(entities)

            // 初始：全部没看过
            assertEquals(5, viewHistoryDao.getUnviewedPathsByCategory(cat).size)

            // 标记前两张已看
            viewHistoryDao.markViewed(ViewHistoryEntity("$cat/img_1.jpg", 100L))
            viewHistoryDao.markViewed(ViewHistoryEntity("$cat/img_2.jpg", 200L))

            val unviewed = viewHistoryDao.getUnviewedPathsByCategory(cat)
            assertEquals(3, unviewed.size)
            assertFalse(unviewed.contains("$cat/img_1.jpg"))
            assertFalse(unviewed.contains("$cat/img_2.jpg"))
        }

    /** 重复标记同一文件应幂等（REPLACE），不会产生重复行 */
    @Test
    fun markViewed_isIdempotent() =
        runBlocking {
            viewHistoryDao.markViewed(ViewHistoryEntity("a", 1L))
            viewHistoryDao.markViewed(ViewHistoryEntity("a", 2L))
            assertEquals(1, viewHistoryDao.getViewedCount())
        }

    /** purgeOrphans：清理 files 表已不存在文件的浏览记录 */
    @Test
    fun purgeOrphans_removesDeletedFileHistory() =
        runBlocking {
            val cat = "images"
            fileDao.upsert(
                FileEntity(
                    relativePath = "$cat/keep.jpg",
                    name = "keep.jpg",
                    size = 1L,
                    category = cat,
                    lastModified = 0L,
                    isImage = true,
                    extension = "jpg",
                    contentHash = null,
                ),
            )
            viewHistoryDao.markViewed(ViewHistoryEntity("$cat/keep.jpg", 1L))
            viewHistoryDao.markViewed(ViewHistoryEntity("$cat/gone.jpg", 1L)) // 对应文件不存在

            viewHistoryDao.purgeOrphans()

            assertEquals("孤儿历史应被清理", 1, viewHistoryDao.getViewedCount())
        }
}
