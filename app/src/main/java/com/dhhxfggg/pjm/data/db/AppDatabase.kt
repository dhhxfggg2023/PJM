package com.dhhxfggg.pjm.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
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
 * 迁移链支持从 v8 起逐级迁移到最新版本（[MIGRATION_8_9] 起已注册在 [MIGRATIONS]）。
 * v7 及更早的数据库没有迁移路径，会按上面的规则 fail-fast（直接崩溃）。
 */
@Database(
    entities = [
        FileEntity::class,
        ViewHistoryEntity::class,
        ManagedAppEntity::class,
        TakeoverJobEntity::class,
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        ChatAttachmentEntity::class,
    ],
    version = AppDatabase.VERSION,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun fileDao(): FileDao

    abstract fun transferQueryDao(): TransferQueryDao

    abstract fun viewHistoryDao(): ViewHistoryDao

    abstract fun managedAppDao(): ManagedAppDao

    abstract fun takeoverJobDao(): TakeoverJobDao

    /** 聊天记录 */
    abstract fun chatDao(): ChatDao

    companion object {
        /**
         * 数据库版本号的**唯一来源**。
         * ### 为什么要有这个常量（真机 CI 换来的）
         * `@Database` 注解是 `AnnotationRetention.BINARY`（`RetentionPolicy.CLASS`），
         * **运行期反射读不到**。测试里写
         * `AppDatabase::class.java.getAnnotation(Database::class.java).version`
         * 拿到的是 null，字段初始化当场 NPE —— 6 条迁移测试一条都没真正执行，
         * 全在构造阶段就挂了，而本地只跑 JVM 单测，所以一直没发现。
         *
         * 现在注解和测试共用这一个常量：改版本号只需改这里，
         * 注解拿它当值（编译期常量，KSP 读得到），测试也直接引用它。
         * 不存在「忘了同步」的可能。
         */
        const val VERSION: Int = 29

        /**
         * v8 → v9：`files` 表换主键。
         *
         * ### 为什么要补这一条
         *
         * 迁移链原本从 9→10 开始，v8 及更早的库没有对应路径 ——
         * Room 找不到迁移就抛异常，应用启动即崩。
         *
         * 历史背景：v9 之前 schema 演进长期依赖 destructive migration
         * （清库重建），没有留下历史 schema JSON，所以这条迁移是**照着 git 里的
         * v8 源码**补出来的，不是照着 schema 文件。
         *
         * v8 与 v9 的差异（v8 的 `FileEntity`）：
         * - 主键是 `relativePath`（TEXT），v9 改成自增的 `id`（INTEGER）；
         * - v8 的索引是 `category` 与 `name`，v9 改成
         *   `relativePath`（unique）/ `category` / `contentHash` / `lastModified`；
         * - 列本身完全一样（id 之外多一个 relativePath 已有）。
         *
         * 做法：建新表 → 按 relativePath 复制数据 → 删旧表 → 改名 → 建新索引。
         * 用相对路径当新表的行序，`id` 按插入顺序自增即可（原来的主键是路径，
         * 本来就没有独立的行号，顺序不影响任何查询）。
         */
        private val MIGRATION_8_9 =
            object : Migration(8, 9) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `files_new` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`relativePath` TEXT NOT NULL, " +
                            "`name` TEXT NOT NULL, " +
                            "`size` INTEGER NOT NULL, " +
                            "`category` TEXT NOT NULL, " +
                            "`lastModified` INTEGER NOT NULL, " +
                            "`isImage` INTEGER NOT NULL, " +
                            "`extension` TEXT NOT NULL, " +
                            "`contentHash` TEXT)",
                    )
                    db.execSQL(
                        "INSERT INTO `files_new` " +
                            "(`relativePath`, `name`, `size`, `category`, `lastModified`, `isImage`, `extension`, `contentHash`) " +
                            "SELECT `relativePath`, `name`, `size`, `category`, `lastModified`, `isImage`, `extension`, `contentHash` " +
                            "FROM `files`",
                    )
                    db.execSQL("DROP INDEX IF EXISTS `index_files_name`")
                    db.execSQL("DROP INDEX IF EXISTS `index_files_category`")
                    db.execSQL("DROP TABLE IF EXISTS `files`")
                    db.execSQL("ALTER TABLE `files_new` RENAME TO `files`")
                    db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_files_relativePath` ON `files` (`relativePath`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_category` ON `files` (`category`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_contentHash` ON `files` (`contentHash`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_lastModified` ON `files` (`lastModified`)")
                }
            }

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
         * 历史行没有独立入库时间，用 lastModified 回填：入库时本来就写 lastModified，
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
         * 老行这两列是 0（身份未知）：按「无法证明不同」处理，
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
         * v17 → v18：新增聊天记录两表。
         *
         * 聊天记录**明文存**（内容列不加任何加密）——
         * 它是随手留的对话，不是资产；加密的代价是换机/清数据后历史直接解不开。
         * 隐私靠「不参与云备份 + 一键清除（二次确认）」兜底。
         * API Key 不在这里 —— 它进 AndroidKeyStore（见 AiCredentialStore）。
         *
         * 只建表，不动任何既有表：既有数据一行都不能少。
         */
        private val MIGRATION_17_18 =
            object : Migration(17, 18) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `chat_sessions` (" +
                            "`id` TEXT NOT NULL, " +
                            "`title` TEXT NOT NULL, " +
                            "`createdAt` INTEGER NOT NULL, " +
                            "`updatedAt` INTEGER NOT NULL, " +
                            "`archived` INTEGER NOT NULL DEFAULT 0, " +
                            "PRIMARY KEY(`id`))",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `chat_messages` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`sessionId` TEXT NOT NULL, " +
                            "`role` TEXT NOT NULL, " +
                            "`content` TEXT NOT NULL, " +
                            "`createdAt` INTEGER NOT NULL, " +
                            "`source` TEXT NOT NULL DEFAULT 'remote', " +
                            "`toolName` TEXT, " +
                            "FOREIGN KEY(`sessionId`) REFERENCES `chat_sessions`(`id`) " +
                            "ON UPDATE NO ACTION ON DELETE CASCADE )",
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_sessionId` ON `chat_messages` (`sessionId`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_createdAt` ON `chat_messages` (`createdAt`)")
                }
            }

        /**
         * v18 → v19：聊天消息补上工具调用标识。
         *
         * 工具结果回喂给模型时要用**原生**的 `role=tool` 消息，
         * 而 OpenAI 兼容协议要求它带 `tool_call_id` 指向那次调用 ——
         * 缺了它，部分服务端直接 400。
         *
         * 这一列也是「工具结果与哪次调用配对」的凭据：一条消息能对上哪次提议。
         *
         * 老行这一列是 null：那是 v18 之前落库的工具结果，
         * 它们没有可对应的调用标识，回喂时按「无标识」处理。
         */
        private val MIGRATION_18_19 =
            object : Migration(18, 19) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `toolCallId` TEXT")
                }
            }

        /**
         * v19 → v20：新增 `reasoning` 列，存模型的推理过程。
         *
         * 推理过程与正文**分开放**：
         *  - 界面上折叠显示（用户想看才看）；
         *  - **不回喂给模型** —— 那是模型的内部草稿，回喂会污染下一轮的上下文。
         *
         * 老行这一列是 null：那是没有推理过程的老消息。
         */
        private val MIGRATION_19_20 =
            object : Migration(19, 20) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `reasoning` TEXT")
                }
            }

        /**
         * v20 → v21：聊天消息新增 token 用量列。
         *
         * token 就是钱。一次带工具调用的问答会连发多轮请求，
         * 每轮都把整段历史重新算一遍输入 —— 不记下来的话，
         * 用户永远不知道「这一问到底花了多少」，账单涨在看不见的地方。
         *
         * 四列分别是：输入 / 输出 / 思考 / 请求轮数。
         * 老行默认 0 = 「没有统计」，界面据此不显示（0 不是「消耗了 0 个」）。
         */
        private val MIGRATION_20_21 =
            object : Migration(20, 21) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `promptTokens` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `completionTokens` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `reasoningTokens` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `requestRounds` INTEGER NOT NULL DEFAULT 0")
                }
            }

        /**
         * v21 → v22：新增 `cachedTokens` 列，记录输入里**命中缓存**的部分。
         *
         * ### 为什么缓存命中值得单独存
         * 它是**最省钱**的一项：命中部分通常按 1/10 甚至更低计价。
         * 一次带工具调用的排查，输入动辄上万 token，其中大部分是重复的历史 ——
         * 命中率高说明钱花得少，命中率低说明每轮都在全价重算。
         * 不单独记下来的话，用户看到「输入 11736」只会觉得贵。
         *
         * 它是 `promptTokens` 的**子集**，不是额外的一部分。
         * 老行默认 0 = 「没命中或不报」。
         */
        private val MIGRATION_21_22 =
            object : Migration(21, 22) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `cachedTokens` INTEGER NOT NULL DEFAULT 0")
                }
            }

        /**
         * v22 → v23：会话新增 `personaId`，记住「这个对话用哪份人格」。
         *
         * ### 为什么挂在会话上而不是全局
         * 用户可能在同一个应用里做两件不同的事（查文件 vs 写东西），
         * 两次对话适合不同的人格。全局只有一个「当前人格」时，
         * 换个对话就得回设置页改一次，改完第一个对话也跟着变了。
         *
         * 存 id 而不是存整份人格：人格内容只有一个所有者（人格库）。
         * 抄一份进会话，用户改完人格后已有会话就永远停在改动前的内容上。
         *
         * 老行这一列是 null = 跟随全局默认人格。
         */
        private val MIGRATION_22_23 =
            object : Migration(22, 23) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `chat_sessions` ADD COLUMN `personaId` TEXT")
                }
            }

        /**
         * v23 → v24：files 表新增 `perceptualHash`，把视频感知指纹从 `contentHash` 里拆出来。
         *
         * ### 为什么要拆
         * 这一列曾是**一列两义**：普通文件存 MD5，视频查重后存 `fp:时长|宽|高|dHash`。
         * 两个写入方抢同一列，谁最后写谁赢：
         *  - 查重跑一遍 → 视频的 MD5 被覆盖成感知指纹；
         *  - 完整性校验再也找不到可比对的 MD5 → 视频全进「未参与校验」；
         *  - 用户点「补建指纹」→ MD5 写回去；
         *  - 下次查重又把 MD5 覆盖掉……
         * 于是「N 个文件缺指纹」这个数字**永远不收敛**，补建多少次都会重新长出来。
         *
         * 拆开之后语义固定：`contentHash` 只存 MD5（完整性校验与字节级查重的唯一依据），
         * `perceptualHash` 只存视频感知指纹。两边互不覆盖。
         *
         * ### 老数据怎么搬
         * 把 `contentHash` 里带 `fp:` 前缀的值搬进新列，**并把 contentHash 置空**
         * （那本来就不是 MD5，留着会被当成损坏去比对）。
         * 置空后这些视频回到「MD5 未建立」，由后台补齐或用户手动「补建指纹」补上 ——
         * 这是如实的「未校验」，不是假装完整。
         *
         * 不带前缀的老视频值无法区分是 MD5 还是早期无前缀感知指纹，
         * 一律**当作 MD5 保留**：若它其实是感知指纹，下一轮查重会因「大小/mtime 对得上」
         * 而复用它并写进 perceptualHash；即便被当成 MD5 参与一次完整性比对，
         * 最坏结果是报一条「内容不一致」，用户可据此重查 —— 不会误删任何文件。
         */
        private val MIGRATION_23_24 =
            object : Migration(23, 24) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `files` ADD COLUMN `perceptualHash` TEXT")
                    // 先搬值再清空：顺序反了就搬不到了
                    db.execSQL(
                        "UPDATE `files` SET `perceptualHash` = `contentHash` " +
                            "WHERE `contentHash` LIKE 'fp:%'",
                    )
                    db.execSQL("UPDATE `files` SET `contentHash` = NULL WHERE `contentHash` LIKE 'fp:%'")
                    // 新列参与视频查重的分组查询
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_files_perceptualHash` ON `files` (`perceptualHash`)",
                    )
                }
            }

        /**
         * v24 → v25：聊天消息新增 `contextTokens` 与 `imagePath`。
         *
         * `contextTokens` 记的是**最后一次请求**实际喂进去的输入 token，
         * 与已有的 `promptTokens`（整轮多步调用的合计）是两个数：
         * 占用量只由最后一次请求决定，拿合计值当占用率会系统性偏高。
         *
         * `imagePath` 存用户随消息发出的图片**文件名**。图片本身落在应用私有目录里：
         * 聊天记录是整段一次读出的，图片塞进同一行会让每次回读都搬运全部图片。
         * 它让「重新生成」能把同一张图再发一次 —— 来源是系统相册选择器给的临时 URI，
         * 重进应用后就打不开了，只靠 URI 还原不出这张图。
         *
         * 两列老行都是 0 / NULL，语义正好是「没有统计」「没有图」。
         */
        private val MIGRATION_24_25 =
            object : Migration(24, 25) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `contextTokens` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `imagePath` TEXT")
                }
            }

        /**
         * v25 → v26：聊天消息新增 `toolStatus`。
         *
         * 记这次工具调用是**成功、被授权策略拒绝、还是执行出错**。
         *
         * 为什么要单独一列：这三者在正文里长得一模一样（都只是一段带边界标记的文本），
         * 用户分不出「AI 想删文件但被闸门拦住了」与「AI 删文件失败了」。
         * 而「闸门今天挡掉了什么」正是用户判断授权机制有没有在起作用最直接的信号 ——
         * 埋在 JSON 文本里等于没有。
         *
         * 老行是 NULL：语义是「不知道」（历史数据没有这个信息），
         * 界面按未知显示，不假装它是成功。
         */
        private val MIGRATION_25_26 =
            object : Migration(25, 26) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `toolStatus` TEXT")
                }
            }

        /**
         * v26 → v27：新增 `chat_attachments` 表，并把历史上的 `imagePath` 搬成附件行。
         *
         * ### 为什么附件要单独成表
         * 一条消息可以带多个附件，而消息行是整段一次读出的：
         * 附件塞进同一行就要么限死数量、要么把 JSON 塞进 TEXT 列，
         * 而绝大多数消息根本没有附件。独立成表后一条 join 就能取回整个会话的附件，
         * 也不会变成「每条消息查一次」的 N+1。
         *
         * ### 为什么要把 imagePath 转成附件行
         * 界面从此只有**一条**渲染路径（按附件画），不必保留
         * 「有附件按附件画、没有附件再看 imagePath」这种两套分支 ——
         * 两套分支里任何一套漏改，表现都是「老消息里的图突然不见了」。
         * 转过来的行 `localName` 指向 `chat_images/` 里那份字节，
         * 与 `imagePath` 原本指向的是同一个文件，不复制、不搬家。
         *
         * `name` 填一个固定占位：历史行里从来没有存过原文件名，
         * 编一个假名字（`image.jpg`）比留空好 —— 留空时气泡里会出现一行空白。
         */
        private val MIGRATION_26_27 =
            object : Migration(26, 27) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `chat_attachments` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`messageId` INTEGER NOT NULL, " +
                            "`kind` TEXT NOT NULL, " +
                            "`source` TEXT NOT NULL, " +
                            "`relativePath` TEXT, " +
                            "`localName` TEXT, " +
                            "`name` TEXT NOT NULL, " +
                            "`size` INTEGER NOT NULL, " +
                            "`mime` TEXT, " +
                            "`durationMs` INTEGER NOT NULL, " +
                            "`createdAt` INTEGER NOT NULL, " +
                            "`text` TEXT, " +
                            "FOREIGN KEY(`messageId`) REFERENCES `chat_messages`(`id`) " +
                            "ON UPDATE NO ACTION ON DELETE CASCADE )",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_chat_attachments_messageId` " +
                            "ON `chat_attachments` (`messageId`)",
                    )
                    // 历史附图 → 附件行。`imagePath` 非空就是「这条消息带了一张图」。
                    db.execSQL(
                        "INSERT INTO `chat_attachments` " +
                            "(`messageId`, `kind`, `source`, `relativePath`, `localName`, `name`, `size`, `mime`, `durationMs`, `createdAt`, `text`) " +
                            "SELECT `id`, 'image', 'local', NULL, `imagePath`, '图片', 0, NULL, 0, `createdAt`, NULL " +
                            "FROM `chat_messages` WHERE `imagePath` IS NOT NULL",
                    )
                }
            }

        /** v27 → v28：附件新增 `remoteFileId`（DeepSeek 每轮都要带上上传后的 file_id，必须落库）。 */
        private val MIGRATION_27_28 =
            object : Migration(27, 28) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `chat_attachments` ADD COLUMN `remoteFileId` TEXT")
                }
            }
        private val MIGRATION_28_29 =
            object : Migration(28, 29) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_files_size` ON `files`(`size`)")
                }
            }
        val MIGRATIONS: Array<Migration> =
            arrayOf(
                /** 显式迁移注册表：从 v8→v9 起，每升一版追加一条；禁止 destructive fallback。 */
                MIGRATION_8_9,
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13,
                MIGRATION_13_14,
                MIGRATION_14_15,
                MIGRATION_15_16,
                MIGRATION_16_17,
                MIGRATION_17_18,
                MIGRATION_18_19,
                MIGRATION_19_20,
                MIGRATION_20_21,
                MIGRATION_21_22,
                MIGRATION_22_23,
                MIGRATION_23_24,
                MIGRATION_24_25,
                MIGRATION_25_26,
                MIGRATION_26_27,
                MIGRATION_27_28,
                MIGRATION_28_29,
            )
    }
}
