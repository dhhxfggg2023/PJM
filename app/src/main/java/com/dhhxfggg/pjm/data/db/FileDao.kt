package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.MapColumn
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.flow.Flow

/** 本文件日志标签（DAO 是接口，不便于加伴生常量，用文件级私有常量即可） */
private const val FILE_DAO_TAG = "FileDao"

/**
 * files 表的读写入口，是库内文件索引的唯一数据来源。
 *
 * 列表查询返回 [Flow]，数据变更时由 Room 的 InvalidationTracker 自动重发；
 * 迁移、批处理等一次性场景使用对应的 *Once / suspend 版本。
 */
@Dao
interface FileDao {
    /**
     * 按入库日聚合数量，给首页热力图用（importedDay 为本地时区自 1970-01-01 起的天数）。
     *
     * 只按 importedDay 分组：此前是对每行现算
     * `date(COALESCE(NULLIF(importedAt,0), lastModified)/1000, 'unixepoch', 'localtime')`，
     * 表达式上没有任何索引可用，四万行必须全表扫再建临时表分组。改列后直接沿
     * index_files_importedDay 有序扫描，边扫边累加，临时 B-tree 不再出现。
     *
     * importedAt 为 0 的老行由迁移按同一规则（退回 lastModified）回填，因此这里不再写
     * COALESCE 兜底 —— 保留表达式会让索引重新失效，等于白改。
     */
    @Query("SELECT importedDay AS epochDay, COUNT(*) AS count FROM files WHERE deletedAt IS NULL GROUP BY importedDay ORDER BY importedDay")
    suspend fun getImportCountsByDay(): List<ImportDayCount>

    /**
     * 库里出现过的「入库日期」（本地时区，yyyy-MM-dd），新的在前。
     * 「发到电脑」按日期挑选时用它列出可选日期，而不是固定给「今天/近 7 天」。
     * 走 importedDay 索引：DISTINCT + ORDER BY DESC 可直接沿索引反向扫描，
     * 取满 limit 条即停，不必先给全表算一遍日期再排序。
     */
    @Query("SELECT DISTINCT importedDay AS epochDay FROM files WHERE deletedAt IS NULL ORDER BY importedDay DESC LIMIT :limit")
    suspend fun getRecentImportDays(limit: Int): List<Int>

    /** 分类内全部文件，按最近修改倒序；id 作为次序的第二排序键保证稳定 */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND category = :category ORDER BY lastModified DESC, id DESC")
    fun getFilesByCategory(category: String): Flow<List<FileEntity>>

    /** 一次性读取（迁移/批处理用，不走 Flow） */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND category = :category ORDER BY lastModified DESC, id DESC")
    suspend fun getFilesByCategoryOnce(category: String): List<FileEntity>

    /**
     * 分类 + 文件大小区间（左闭右开）的列表流，供热力图的「大小分布」按档查看。
     *
     * 排序与 [getFilesByCategory] 严格一致：列表页按 lastModified 分日期表头，
     * 排序一旦不同，筛选后的列表会看起来顺序错乱。
     *
     * 上界用 [Long.MAX_VALUE] 表示无上限（最后一档「X 以上」）：Room 的 Long 形参不接受 null，
     * 哨兵值省去「只有下界」的重载，且 size < MAX_VALUE 恒真，语义不变。
     *
     * size 上不建索引：index_files_category_id 已把范围收敛到单个分类，分类内行数在万级以下，
     * WHERE 过滤足够；不在内存中二次筛选，避免把整个分类的实体读进内存。
     */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND category = :category AND size >= :minSize AND size < :maxSize ORDER BY lastModified DESC, id DESC")
    fun getFilesByCategoryAndSizeRange(
        category: String,
        minSize: Long,
        maxSize: Long,
    ): Flow<List<FileEntity>>

    /** 软删除：仅改数据库行，物理文件留在 pjm_vault/ 原位置不动 */
    @Query("UPDATE files SET deletedAt = :deletedAt, originalCategory = :originalCategory WHERE relativePath = :relativePath AND deletedAt IS NULL")
    suspend fun markDeleted(
        relativePath: String,
        deletedAt: Long,
        originalCategory: String,
    )

    /** 只改库内显示名；磁盘文件名（relativePath）保持不变 */
    @Query("UPDATE files SET name = :name WHERE relativePath = :relativePath")
    suspend fun updateDisplayName(
        relativePath: String,
        name: String,
    )

    /**
     * 回写查重算出的两条指纹 + 磁盘事实（size / lastModified）。
     *
     * ### 为什么必须同步写 size 与 lastModified
     * 库里这一对值是「库里那份指纹对应的是哪一份磁盘内容」的凭据。
     * 只回写哈希而不对齐它们，「大小与 mtime 都没变才可复用」的条件永远不成立，
     * 下一轮查重会把全部嫌疑文件重读一遍算 MD5 —— 修掉误删的代价变成「每次查重都全量重算」。
     *
     * ### 为什么是定向 UPDATE 而不是整行 upsert
     * 查重要跑很久，这段时间里用户可能已经把某些文件删了。
     * 整行 upsert 会把刚删掉的行重新插回去，变成「有行、无文件」的幽灵条目；
     * UPDATE 命中 0 行就什么也不做，正是我们要的语义。也不整行覆盖，
     * 免得把期间改过的 name / importedAt 写回旧值。
     */
    @Query(
        "UPDATE files SET contentHash = :contentHash, perceptualHash = :perceptualHash, " +
            "size = :size, lastModified = :lastModified WHERE relativePath = :relativePath",
    )
    suspend fun updateHashesAndDiskFacts(
        relativePath: String,
        contentHash: String?,
        perceptualHash: String?,
        size: Long,
        lastModified: Long,
    )

    /**
     * 只回写内容指纹（MD5）。
     *
     * 指纹是**异步**补算的（后台补齐、补建指纹按钮）。用整行 upsert 回写时，
     * 算指纹期间被删掉的行会被重新插回去 —— 变成打不开的幽灵条目。
     * UPDATE 命中 0 行则什么都不做。
     */
    @Query("UPDATE files SET contentHash = :hash WHERE relativePath = :relativePath")
    suspend fun updateContentHash(
        relativePath: String,
        hash: String,
    )

    /** 按唯一相对路径查一条活跃文件，未命中返回 null */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND relativePath = :relativePath LIMIT 1")
    suspend fun findByRelativePath(relativePath: String): FileEntity?

    /** 只改分类标签，不动磁盘路径（relativePath 才是定位依据） */
    @Query("UPDATE files SET category = :category WHERE relativePath = :relativePath")
    suspend fun updateCategory(
        relativePath: String,
        category: String,
    )

    /** 全库文件，按最近修改倒序 */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL ORDER BY lastModified DESC, id DESC")
    fun getAllFiles(): Flow<List<FileEntity>>

    /** 批量写入：以 relativePath 唯一索引为冲突键插入或覆盖，单事务完成 */
    @Upsert
    suspend fun upsertAll(files: List<FileEntity>)

    /** 单条写入，语义同 [upsertAll] */
    @Upsert
    suspend fun upsert(file: FileEntity)

    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND name = :name ORDER BY id LIMIT 1")
    suspend fun findFirstByName(name: String): FileEntity?

    /**
     * 某个文件名在库里是否已经存在（只看名字）。
     *
     * 给「按名字补灌示例素材」用（调试版）。与 [isDuplicate] 的区别：
     * 那个是入库去重（名字 + 大小，再比内容哈希），这里只回答
     * 「这个文件我们灌过没有」—— 两份同名不同大小的样本是两件独立的事。
     */
    @Query("SELECT EXISTS(SELECT 1 FROM files WHERE deletedAt IS NULL AND name = :name)")
    suspend fun existsByName(name: String): Boolean

    /** 是否存在同名同大小的记录（去重预判） */
    @Query("SELECT EXISTS(SELECT 1 FROM files WHERE deletedAt IS NULL AND name = :name AND size = :size)")
    suspend fun isDuplicate(
        name: String,
        size: Long,
    ): Boolean

    /** 取一条同名同大小的记录作为候选，供入库前按内容哈希确认为真重复 */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND name = :name AND size = :size LIMIT 1")
    suspend fun findDuplicateCandidate(
        name: String,
        size: Long,
    ): FileEntity?

    /**
     * 某个分类下全部文件的 (名字, 大小)。
     *
     * 「从电脑取回」用它一次性建去重集合，不要逐个文件查库：分类可达数万条，
     * 逐条按 (分类, 名字, 大小) 查询没有对应复合索引，整体退化为 O(n²)。
     *
     * 判定依据取数据库而非旁路账本：数据库行随文件一起删除，手机上删掉的文件
     * 下次取回能重新下载；只增不减的账本做不到。
     */
    @Query("SELECT name, size FROM files WHERE deletedAt IS NULL AND category = :category")
    suspend fun getNameSizesByCategory(category: String): List<NameSize>

    /** 按相对路径删除单条记录 */
    @Query("DELETE FROM files WHERE relativePath = :relativePath")
    suspend fun deleteByRelativePath(relativePath: String)

    @Query("DELETE FROM files WHERE relativePath IN (:paths)")
    suspend fun _internalDeleteByRelativePaths(paths: List<String>)

    @Query("UPDATE files SET relativePath = :newPath, name = :newName WHERE relativePath = :oldPath")
    suspend fun _internalUpdateRelativePath(
        oldPath: String,
        newPath: String,
        newName: String,
    ): Int

    /**
     * 单事务改名：把一条记录的 relativePath / name 迁移到新值，其余字段保持不变。
     *
     * 必须在同一事务内完成：拆成「删旧行 + 插新行」两条语句时，进程在中间被杀会留下
     * 「磁盘文件已改名、数据库没有对应行」的状态，UI 完全看不到，只能手动全量同步找回。
     *
     * 目标路径若残留**陈旧**记录，先删除再更新，避免 relativePath 唯一索引冲突。
     * 但「陈旧」必须由调用方用磁盘事实确认（见 [targetFileExistedBeforeRename]）。
     *
     * @param targetFileExistedBeforeRename 本次改名之前，目标路径在磁盘上是否已经存在真实文件。
     *   DAO 看不到磁盘，只能由调用方告知：为 true 时目标行索引的是一个真文件，
     *   绝不能当成陈旧记录删掉。
     * @return 实际更新的行数；0 表示本次没有写入任何行（父行不存在 / 目标行受保护而放弃），
     *   调用方必须据此回滚磁盘改名，否则磁盘与索引会长期不一致
     */
    @Transaction
    suspend fun renameRelativePath(
        oldPath: String,
        newPath: String,
        newName: String,
        targetFileExistedBeforeRename: Boolean = false,
    ): Int {
        if (oldPath == newPath) return _internalUpdateRelativePath(oldPath, newPath, newName)
        // 先确认父行存在，再决定是否处理目标行：无条件先删目标行时，父行若不存在
        // （索引已与磁盘脱节，或刚被别处同步删掉），DELETE 照常执行而 UPDATE 影响 0 行，
        // 目标路径上那条记录已被删除，文件随即成为幽灵条目，只能再跑一次全量同步找回。
        if (findByRelativePath(oldPath) == null) return 0
        // 目标行的去留取决于磁盘事实：目标文件在本次改名之前就存在时，该行索引的是真实文件，
        // 直接 DELETE 会让它在列表里消失而磁盘仍在。此时记警告并放弃本次改名，
        // 由调用方回滚磁盘改名，保持两边一致。
        if (findByRelativePath(newPath) != null) {
            if (targetFileExistedBeforeRename) {
                PjmLogger.w(
                    FILE_DAO_TAG,
                    "改名放弃：目标路径已有真实文件，不覆盖其索引记录 $newPath（来自 $oldPath）",
                )
                return 0
            }
            // 目标行确属陈旧（对应文件此前并不存在），删除以避免唯一索引冲突
            _internalDeleteByRelativePaths(listOf(newPath))
        }
        return _internalUpdateRelativePath(oldPath, newPath, newName)
    }

    /**
     * 单事务「改路径 + 改分类」：分类迁移专用。
     *
     * 拆成两次调用时，进程在中间被杀会留下「文件已搬到新目录、索引仍指向旧目录」——
     * 文件从所有列表消失，且下次全量同步才可能找回。必须原子。
     *
     * @return 实际更新的行数；0 表示父行不存在，调用方必须据回滚磁盘改名
     */
    @Transaction
    suspend fun renameRelativePathAndCategory(
        oldPath: String,
        newPath: String,
        newName: String,
        category: String,
        targetFileExistedBeforeRename: Boolean = false,
    ): Int {
        val updated =
            renameRelativePath(
                oldPath = oldPath,
                newPath = newPath,
                newName = newName,
                targetFileExistedBeforeRename = targetFileExistedBeforeRename,
            )
        if (updated > 0) _internalUpdateCategory(newPath, category)
        return updated
    }

    /** 只改分类标签（[renameRelativePathAndCategory] 的事务内部使用） */
    @Query("UPDATE files SET category = :category WHERE relativePath = :relativePath")
    suspend fun _internalUpdateCategory(
        relativePath: String,
        category: String,
    ): Int

    /**
     * 批量删除。
     *
     * 按 900 分块：SQLite 单条语句的绑定变量数有上限，整表一次 IN (...) 会超限。
     */
    @Transaction
    suspend fun deleteByRelativePaths(paths: List<String>) {
        paths.chunked(900).forEach { chunk ->
            _internalDeleteByRelativePaths(chunk)
        }
    }

    /** 清空 files 表（只在整库替换的 [replaceAll] 内使用） */
    @Query("DELETE FROM files")
    suspend fun clearAll()

    /**
     * 库里**真实存在**的分类（有文件才算）。
     *
     * 聊天附件的选择器要按分类筛选。列出七个固定分类的话，
     * 用户点进「音频」发现是空的 —— 而他其实只是没有音频文件。
     * 只列有内容的分类，每一个点进去都有东西。
     */
    @Query("SELECT DISTINCT category FROM files WHERE deletedAt IS NULL ORDER BY category")
    suspend fun getDistinctCategories(): List<String>

    /** 分类到文件数的映射流 */
    @Query("SELECT category, COUNT(*) as count FROM files WHERE deletedAt IS NULL GROUP BY category")
    fun getCategoryCountsFlow(): Flow<
        Map<
            @MapColumn(columnName = "category")
            String,
            @MapColumn(columnName = "count")
            Int,
        >,
    >

    /** 分类到累计字节数的映射流 */
    @Query("SELECT category, SUM(size) as totalSize FROM files WHERE deletedAt IS NULL GROUP BY category")
    fun getCategorySizesFlow(): Flow<
        Map<
            @MapColumn(columnName = "category")
            String,
            @MapColumn(columnName = "totalSize")
            Long,
        >,
    >

    /** 分类内每个文件的字节数；热力图按大小分档统计时一次性取回 */
    @Query("SELECT size FROM files WHERE deletedAt IS NULL AND category = :category")
    suspend fun getSizesByCategory(category: String): List<Long>

    /** 只返回「至少出现两次」的大小，供查重先缩小候选集，避免把全库实体读进内存 */
    @Query("SELECT size FROM files WHERE deletedAt IS NULL GROUP BY size HAVING COUNT(*) > 1")
    suspend fun getDuplicateSizes(): List<Long>

    /** 只返回「至少出现两次」的 MD5 */
    @Query("SELECT contentHash FROM files WHERE deletedAt IS NULL AND contentHash IS NOT NULL GROUP BY contentHash HAVING COUNT(*) > 1")
    suspend fun getDuplicateContentHashes(): List<String>

    /** 只返回「至少出现两次」的感知指纹（视频） */
    @Query("SELECT perceptualHash FROM files WHERE deletedAt IS NULL AND perceptualHash IS NOT NULL GROUP BY perceptualHash HAVING COUNT(*) > 1")
    suspend fun getDuplicatePerceptualHashes(): List<String>

    /** 按大小批量取候选实体；调用方负责分块，避免 SQLite 变量数上限 */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND size IN (:sizes)")
    suspend fun getFilesBySizes(sizes: List<Long>): List<FileEntity>

    /** 按 MD5 批量取候选实体；调用方负责分块 */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND contentHash IN (:hashes)")
    suspend fun getFilesByContentHashes(hashes: List<String>): List<FileEntity>

    /** 按感知指纹批量取候选实体；调用方负责分块 */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND perceptualHash IN (:hashes)")
    suspend fun getFilesByPerceptualHashes(hashes: List<String>): List<FileEntity>

    /** 分类内文件数，随机抽取按它计算 offset 上界与均匀分布 */
    @Query("SELECT COUNT(*) FROM files WHERE deletedAt IS NULL AND category = :category")
    suspend fun getCountByCategory(category: String): Int

    /** 总文件数：启动时判断库是否为空（避免把 4 万条实体全读进内存） */
    @Query("SELECT COUNT(*) FROM files")
    suspend fun getTotalFileCount(): Long

    /** 全库总字节数的实时聚合；空表时为 null，由调用方换成 0 */
    @Query("SELECT SUM(size) FROM files")
    fun getTotalSizeFlow(): Flow<Long?>

    /**
     * 按分类内第 N 条（id 升序）取一条：调用方先用 [getCountByCategory] 生成随机 offset，再逐个取。
     *
     * 不走 `ORDER BY RANDOM()`：它要对该分类全表排序并建临时表，大分类下每次抽取都卡顿，
     * 索引也完全用不上。随机性的均匀与去重由调用方负责。
     */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND category = :category ORDER BY id LIMIT 1 OFFSET :offset")
    suspend fun getFileByOffset(
        category: String,
        offset: Int,
    ): FileEntity?

    /**
     * 随机抽取用的键集游标：取分类内 id >= [startId] 的第一条。
     *
     * `ORDER BY id LIMIT 1 OFFSET n` 要逐条跳过 n 行，抽取批量大时退化成反复扫描；
     * `id >= :startId` 借助 (category, id) 复合索引直接 seek，复杂度为 O(log n)。
     */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND category = :category AND id >= :startId ORDER BY id LIMIT 1")
    suspend fun getFirstFileAtOrAfterId(
        category: String,
        startId: Long,
    ): FileEntity?

    /** 分类内最小 id（随机起点的下界 + 游标到尾部时的绕回） */
    @Query("SELECT MIN(id) FROM files WHERE deletedAt IS NULL AND category = :category")
    suspend fun getMinIdByCategory(category: String): Long?

    /** 分类内最大 id（随机起点的上界） */
    @Query("SELECT MAX(id) FROM files WHERE deletedAt IS NULL AND category = :category")
    suspend fun getMaxIdByCategory(category: String): Long?

    /** 主键键集分页：按 id 顺序取一页，发现页看完全部后翻页浏览使用 */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND category = :category AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun getFilesByCategoryPage(
        category: String,
        afterId: Long,
        limit: Int,
    ): List<FileEntity>

    /**
     * 按相对路径键集分页（全库，不分类）。
     *
     * 完整性抽查只需要「游标之后的下一批」，而原来的实现把整表读进来再排序取窗口 ——
     * 库到几万行时，一次抽查就分配几十 MB 实体（用户明确要求按「无限大库」设计）。
     * `relativePath` 有唯一索引，这条查询只回 [limit] 行。
     */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND relativePath > :afterPath ORDER BY relativePath LIMIT :limit")
    suspend fun getFilesByPathPage(
        afterPath: String,
        limit: Int,
    ): List<FileEntity>

    /**
     * 取「内容指纹缺失」的一页（键集分页），供
     * [com.dhhxfggg.pjm.domain.util.FingerprintBackfill] 用。
     *
     * ### 为什么不让调用方在内存里筛
     * 之前是逐分类把整表读进来再 `take(40)`：四万行的库每 3 秒分配四万个实体、
     * 只为挑 40 行。这条 SQL 只回「缺指纹」的行，一页最多 limit 行。
     *
     * ### 判据必须与 `IntegritySweeper.isHashComparable` 一致
     * 「可比」= 非空、且**不是**感知指纹（迁移前的历史数据把 `fp:` 前缀的指纹
     * 写进了这一列，拿它当 MD5 比会得到「全部损坏」）。
     * 用 `substr(...) = :perceptualPrefix` 而不是 `LIKE`：前缀里将来若出现
     * `%` / `_`，LIKE 会把它当通配符，判据就漂了。前缀本身由调用方传入
     * （与 `isHashComparable` 共用同一个常量），不写死在 SQL 里。
     */
    @Query(
        "SELECT * FROM files WHERE deletedAt IS NULL AND id > :afterId " +
            "AND (contentHash IS NULL OR substr(contentHash, 1, :prefixLength) = :perceptualPrefix) " +
            "ORDER BY id LIMIT :limit",
    )
    suspend fun getFilesMissingContentHash(
        afterId: Long,
        perceptualPrefix: String,
        prefixLength: Int,
        limit: Int,
    ): List<FileEntity>

    /** 与 [getFilesMissingContentHash] 同一判据的计数：只用于进度分母，不读行 */
    @Query(
        "SELECT COUNT(*) FROM files WHERE deletedAt IS NULL AND contentHash IS NULL " +
            "OR substr(contentHash, 1, :prefixLength) = :perceptualPrefix",
    )
    suspend fun countFilesMissingContentHash(
        perceptualPrefix: String,
        prefixLength: Int,
    ): Int

    /**
     * 键集分页 + 分类 + 名称子串过滤，供 AI 的 `list_cabinet` 用。
     *
     * ### 为什么要有这条
     * AI 列清单时，库里有四万条文件是常态。把整表读进内存再 `take(limit)`
     * 既是几 MB 的无用分配，又让「先 `.first()` 再截断」这个写法看起来像分页、其实不是。
     * 键集游标（`id > :afterId`）配合 (category, id) 复合索引，每页只读 limit 行。
     *
     * ### 名称过滤为什么要 LIKE
     * `name` 存的是**导入时的原文件名**（不是磁盘上的 UUID），所以它值得被搜。
     * 前缀通配 `foo%` 能用上索引，`%foo%` 不能 —— 但这里要的就是「包含」，
     * 只能全表扫。实测规模（几万行）下 SQLite 扫一遍 name 仍在几十毫秒量级，
     * 且这条查询只在 AI 主动要求「找某个文件」时才发。
     *
     * @param category 分类；空串表示不限分类
     * @param nameFilter 名称子串；空串表示不过滤
     */
    @Query(
        "SELECT * FROM files WHERE deletedAt IS NULL AND (:category = '' OR category = :category) " +
            "AND (:nameFilter = '' OR name LIKE '%' || :nameFilter || '%') " +
            "AND id > :afterId ORDER BY id LIMIT :limit",
    )
    suspend fun getFilesByQueryPage(
        category: String,
        nameFilter: String,
        afterId: Long,
        limit: Int,
    ): List<FileEntity>

    /**
     * 按同一条件数一数总数（不含分页）。
     *
     * 模型必须知道「一共有多少条，我看到的是第几页」——
     * 否则它会把第一页当成全部，会基于不完整的清单下结论。
     */
    @Query(
        "SELECT COUNT(*) FROM files WHERE deletedAt IS NULL AND (:category = '' OR category = :category) " +
            "AND (:nameFilter = '' OR name LIKE '%' || :nameFilter || '%')",
    )
    suspend fun countFilesByQuery(
        category: String,
        nameFilter: String,
    ): Int

    /** 取分类内 id 最大的文件，作为「最新」封面候选；走主键，O(log n) */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND category = :category ORDER BY id DESC LIMIT 1")
    suspend fun getLatestFileByCategory(category: String): FileEntity?

    /** 分类内全部相对路径（只取一列，供目录比对与批量删除） */
    @Query("SELECT relativePath FROM files WHERE deletedAt IS NULL AND category = :category")
    suspend fun getAllPathsByCategory(category: String): List<String>

    /**
     * 按相对路径集合批量取实体。
     *
     * 按 900 分块：与 [deleteByRelativePaths] 同理，单条 IN (...) 的绑定变量数不能超 SQLite 上限。
     */
    @Transaction
    suspend fun getFilesByPaths(paths: List<String>): List<FileEntity> = paths.chunked(900).flatMap { _internalGetFilesByPaths(it) }

    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND relativePath IN (:paths)")
    suspend fun _internalGetFilesByPaths(paths: List<String>): List<FileEntity>

    /** 整库替换：清空后写入新集合，单事务原子完成 */
    @Transaction
    suspend fun replaceAll(entities: List<FileEntity>) {
        clearAll()
        upsertAll(entities)
    }

    /**
     * 按分类整体替换：删除该分类旧行后插入新行，单事务原子完成。
     *
     * 全量同步按分类替换而不走 [replaceAll]：整库重写要处理数万行，且任何一个分类读取失败
     * 都会连带清掉其它分类。按分类替换后，每个分类各自原子，未参与本次同步的分类不受影响。
     */
    @Transaction
    suspend fun replaceCategory(
        category: String,
        entities: List<FileEntity>,
    ) {
        _internalDeleteByCategory(category)
        upsertAll(entities)
    }

    /**
     * 多个分类一起、在【同一个事务】里整体替换（全量同步专用）。
     *
     * 必须收在单个事务内，不能按分类各开一个事务（即逐次调用 [replaceCategory]）：
     * 重建过程中进程被杀、OOM 或被强停时，只有前几个分类是新行、其余仍是旧行，
     * 索引会停在「一半新一半旧」的状态且界面没有任何提示。单事务下要么全部生效、
     * 要么全部回滚，被杀时数据库仍是同步前那份完整索引。
     *
     * 空分类也必须出现在 map 里（value 为空列表 = 清空该分类），否则磁盘上已不存在的残留行
     * 永远清不掉；遍历顺序沿用 map 的迭代顺序，与逐分类调用时的写入顺序一致。
     */
    @Transaction
    suspend fun replaceCategories(entitiesByCategory: Map<String, List<FileEntity>>) {
        entitiesByCategory.forEach { (category, entities) ->
            _internalDeleteByCategory(category)
            upsertAll(entities)
        }
    }

    @Query("DELETE FROM files WHERE category = :category")
    suspend fun _internalDeleteByCategory(category: String)
}
