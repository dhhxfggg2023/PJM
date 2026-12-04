package com.dhhxfggg.pjm.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.ManagedAppEntity
import com.dhhxfggg.pjm.data.model.TakeoverJobEntity
import com.dhhxfggg.pjm.data.model.ViewHistoryEntity

/**
 * PJM 的 Room 数据库，集中声明实体表、版本号与迁移链。
 *
 * ### Schema 演进规则
 * 1. 任何实体/DAO 的结构变更都必须 version +1，并在 [MIGRATIONS] 中注册对应的
 *    [Migration]，禁止使用 destructive fallback。
 * 2. [exportSchema] 已开启，每次编译生成 `app/schemas/…/N.json`；把生成的 JSON 一并提交，
 *    迁移的编写与测试都依赖它。
 * 3. 未注册迁移而版本不一致时 App 直接崩溃（fail-fast）：宁可启动即报错，也不静默删库重建，
 *    否则用户会以为文件全部丢失。
 *
 * 迁移表自 v9→v10 起建立：v8 及更早的数据库没有迁移路径，会按上面的规则崩溃。
 * 若确认仍有 v8 在网，补 MIGRATION_8_9 或提供升级引导。
 */
@Database(
    entities = [FileEntity::class, ViewHistoryEntity::class, ManagedAppEntity::class, TakeoverJobEntity::class],
    version = 17,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun fileDao(): FileDao

    abstract fun viewHistoryDao(): ViewHistoryDao

    abstract fun managedAppDao(): ManagedAppDao

    abstract fun takeoverJobDao(): TakeoverJobDao

    companion object {
        /**
         * v9 → v10：新增浏览历史表，供发现页做「没看过优先」。
         * 只建表与索引，不改动 files 表。
         */
        private val MIGRATION_9_10 =
            object : Migration(9, 10) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `view_history` (" +
                            "`relativePath` TEXT NOT NULL, " +
                            "`viewedAt` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`relativePath`))",
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_view_history_viewedAt` ON `view_history` (`viewedAt`)")
                }
            }

        /**
         * v10 → v11：删除废弃表 novels / chapters / download_tasks 及其索引。
         *
         * Room 不会自动删除从 [entities] 中移除的表，它们会一直留在用户的数据库文件里。
         * 语句全部带 IF EXISTS，全新安装与已升级的库都能安全执行，不触碰 files / view_history。
         */
        private val MIGRATION_10_11 =
            object : Migration(10, 11) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("DROP INDEX IF EXISTS `index_chapters_novelId`")
                    db.execSQL("DROP INDEX IF EXISTS `index_chapters_orderIndex`")
                    db.execSQL("DROP TABLE IF EXISTS `chapters`")
                    db.execSQL("DROP TABLE IF EXISTS `novels`")
                    db.execSQL("DROP TABLE IF EXISTS `download_tasks`")
                }
            }

        /**
         * v11 → v12：「应用接管」新增两张表。
         *
         * - managed_apps：被接管的应用（包名主键）
         * - takeover_jobs：每个被接管文件的处理记录（uri 主键，天然去重）
         *
         * SQL 必须与 Room 为实体生成的 schema 逐字一致（列顺序/类型/默认值/索引名），
         * 否则 appendMigrations 校验失败；DatabaseMigrationTest 走真实迁移链路验证。
         */
        private val MIGRATION_11_12 =
            object : Migration(11, 12) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `managed_apps` (" +
                            "`packageName` TEXT NOT NULL, " +
                            "`displayName` TEXT NOT NULL, " +
                            "`addedAt` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`packageName`))",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `takeover_jobs` (" +
                            "`uri` TEXT NOT NULL, " +
                            "`status` TEXT NOT NULL, " +
                            "`createdAt` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`uri`))",
                    )
                }
            }

        /**
         * v12 → v13：files 表新增 importedAt（入库时间）。
         *
         * 历史行没有独立入库时间，用 lastModified 回填：旧版本入库时就写 lastModified，
         * 回填值即真实入库时间。此后两列分别写入，互不影响。
         */
        private val MIGRATION_12_13 =
            object : Migration(12, 13) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `files` ADD COLUMN `importedAt` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE `files` SET `importedAt` = `lastModified` WHERE `importedAt` = 0")
                }
            }

        /**
         * v13 → v14：分类列表复合索引 (category, lastModified)。
         * 分类页查询是 WHERE category=? ORDER BY lastModified DESC，只有单列索引时
         * SQLite 要读出该分类全部行再排序；复合索引直接按顺序取。只加索引，不改数据。
         */
        private val MIGRATION_13_14 =
            object : Migration(13, 14) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_files_category_lastModified` ON `files` (`category`, `lastModified`)",
                    )
                }
            }

        /**
         * v14 → v15：为大库查询补两个索引（只加索引，不改数据）。
         *
         * - `files(category, id)`：随机抽取与键集分页是 `WHERE category=? AND id >= ? ORDER BY id`，
         *   `(category, lastModified)` 覆盖不了这种访问路径，复合索引可直接 seek。
         * - `takeover_jobs(status)`：设置页按状态 COUNT/IN 清理，避免全表扫描。
         *
         * 两条都是 `CREATE INDEX IF NOT EXISTS`，重复执行安全。
         */
        private val MIGRATION_14_15 =
            object : Migration(14, 15) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_category_id` ON `files` (`category`, `id`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_takeover_jobs_status` ON `takeover_jobs` (`status`)")
                }
            }

        /**
         * v15 → v16：files 表新增 importedDay（本地时区入库日，自 1970-01-01 起的天数）。
         *
         * 热力图按天聚合与「可选日期」原本对每行现算 `date(COALESCE(...),'unixepoch','localtime')`，
         * 表达式上没有索引可用，四万行要全表扫并建临时表。改成实体列 + 索引后，
         * 聚合变成对索引的有序扫描。
         *
         * 回填规则必须与实体里的 [FileEntity.importedDayOf] 完全一致：
         * importedAt 为 0 的老行退回 lastModified，再按 **本地时区** 折算成天数。
         * SQLite 的 `'localtime'` 修饰符用的正是设备本地时区，与 Kotlin 侧
         * `TimeZone.getDefault().getOffset(...)` 同源，所以直接让 SQLite 算，
         * 不把几万行读进内存。
         *
         * 注意：`date(..., 'localtime')` 得到的是当天 0 点的 UTC 毫秒再除以一天的毫秒数，
         * 与 Kotlin 侧「本地时间整除」等价；用 julianday 换算成整数天更直接。
         */
        private val MIGRATION_15_16 =
            object : Migration(15, 16) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `files` ADD COLUMN `importedDay` INTEGER NOT NULL DEFAULT 0")
                    // 回填：本地时区当天 0 点对应的 Unix 秒 ÷ 86400 = 自 1970-01-01 起的天数
                    db.execSQL(
                        "UPDATE `files` SET `importedDay` = CAST(" +
                            "strftime('%s', date(COALESCE(NULLIF(`importedAt`, 0), `lastModified`) / 1000, " +
                            "'unixepoch', 'localtime')) / 86400 AS INTEGER)",
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_importedDay` ON `files` (`importedDay`)")
                }
            }

        /**
         * v16 → v17：接管账本补上文件身份（大小 + 修改时间）。
         *
         * 账本主键是路径，而路径不是身份：用户删掉原图后用同一个文件名再存一张新图，
         * 旧账本行会把新图当成「当初那个删不掉的文件」——目录深扫的自愈分支直接把它删掉，
         * 媒体通道则因「已处理」跳过它。两种都是销毁用户数据。
         *
         * 补上登记时的大小与修改时间后，判定「是同一个文件」有了依据。
         *
         * 老行这两列是 0（身份未知）：按「无法证明不同」处理，行为与旧版一致，
         * 只是不会对它们执行基于身份判断的破坏性删除。
         */
        private val MIGRATION_16_17 =
            object : Migration(16, 17) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `takeover_jobs` ADD COLUMN `size` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE `takeover_jobs` ADD COLUMN `lastModified` INTEGER NOT NULL DEFAULT 0")
                }
            }

        /**
         * 显式迁移注册表。
         */
        val MIGRATIONS: Array<Migration> =
            arrayOf(
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13,
                MIGRATION_13_14,
                MIGRATION_14_15,
                MIGRATION_15_16,
                MIGRATION_16_17,
            )
    }
}
