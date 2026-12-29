package com.dhhxfggg.pjm.data.repository

import android.net.Uri
import com.dhhxfggg.pjm.data.db.ImportDayCount
import com.dhhxfggg.pjm.data.db.NameSize
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.DuplicateGroup
import com.dhhxfggg.pjm.domain.util.IngestionSummary
import com.dhhxfggg.pjm.domain.util.IntegrityReport
import kotlinx.coroutines.flow.Flow
import java.io.File

/**
 * 库内文件的读写出口：视图模型与后台任务都经由它与数据层交互。
 *
 * 读侧以 [Flow] 暴露列表与聚合值，写侧是挂起函数；具体落盘与加密由
 * 实现类委托给 domain/util 中的 CabinetManager 与 IngestionEngine。
 */
interface FileRepository {
    val allFiles: Flow<List<FileEntity>>
    val categoryCounts: Flow<Map<String, Int>>
    val categorySizes: Flow<Map<String, Long>>
    val totalSize: Flow<Long>

    fun getFilesByCategory(category: String): Flow<List<FileEntity>>

    /**
     * 键集分页 + 过滤，供 AI 列清单用。
     *
     * ### 为什么不直接用 [getFilesByCategory] 再 take
     * 那个流是「整个分类的实体列表」——四万条文件时一次调用就要几 MB 分配，
     * 而模型最终只看得见前 50 条。这条是**按页取**，每页只读 limit 行。
     *
     * @param category 分类；空串 = 不限分类
     * @param nameFilter 名称子串（按原文件名匹配）；空串 = 不过滤
     * @param afterId 只取 id 大于它的行；首页传 0
     * @param limit 本页最多条数
     */
    suspend fun getFilesByQueryPage(
        category: String,
        nameFilter: String,
        afterId: Long,
        limit: Int,
    ): List<FileEntity>

    /** 按与 [getFilesByQueryPage] 相同的条件数总数（不含分页） */
    suspend fun countFilesByQuery(
        category: String,
        nameFilter: String,
    ): Int

    /**
     * 分类 + 大小区间（左闭右开）的文件流。
     *
     * [maxSize] 传 [Long.MAX_VALUE] 表示无上限（热力图最后一档「X 以上」），
     * 调用方无需为「有没有上界」准备两条查询链。
     */
    fun getFilesByCategoryAndSizeRange(
        category: String,
        minSize: Long,
        maxSize: Long,
    ): Flow<List<FileEntity>>

    suspend fun deleteFile(entity: FileEntity)

    suspend fun deleteFiles(entities: List<FileEntity>)

    /**
     * 启动时的全量扫描：把磁盘与数据库对齐。
     *
     * [onProgress] 是 0..1 的进度回调，供启动页的自动找回展示。
     */
    suspend fun initialize(onProgress: (Float) -> Unit = {})

    suspend fun syncDatabase()

    /** 只改库内显示名（磁盘上的 UUID 文件名不动） */
    suspend fun updateDisplayName(
        relativePath: String,
        name: String,
    )

    /**
     * 用音频内嵌标签的标题改写库内显示名，不改磁盘文件名。
     *
     * 只处理显示名仍是机器名（UUID/哈希/纯数字）的条目，已改过的跳过。
     */
    suspend fun backfillAudioNames()

    suspend fun getRandomFileByCategory(category: String): FileEntity?

    /**
     * 取一张封面。
     *
     * @param daySeed 非空时按日期种子确定性挑选，同一天取到同一张；为空则随机挑。
     */
    suspend fun getCoverFile(
        category: String,
        daySeed: Int?,
    ): FileEntity?

    /** 库内文件总数（启动判断用，不加载实体） */
    suspend fun totalFileCount(): Long

    /** 取分类内最新的文件，可直接作封面；按主键查询，O(log n) */
    suspend fun getLatestFileByCategory(category: String): FileEntity?

    /**
     * 入库：把 [uris] 指向的文件搬进资源柜并按需加密。
     *
     * 返回值汇总成功、重复、失败与不支持的数量；失败与不支持分别通过
     * [onUnsupported] 与 [onStatus] 回传给界面。
     */
    suspend fun storeFiles(
        uris: List<Uri>,
        password: String?,
        onStatus: (String) -> Unit,
        onProgress: (Float) -> Unit,
        onUnsupported: (Uri, String) -> Unit,
    ): IngestionSummary

    suspend fun packAndEncrypt(
        uris: List<Uri>,
        onProgress: (Float) -> Unit,
    ): Result<Int>

    suspend fun getNextCabinetPath(
        category: String,
        originalName: String,
    ): File

    suspend fun extractPjmToCabinet(entity: FileEntity)

    suspend fun getFileByPath(relativePath: String): FileEntity?

    /** 按显示名精确查一条；同名时取最早入库的一条。 */
    suspend fun getFileByName(name: String): FileEntity?

    suspend fun performIntegrityCheck(onProgress: (Float) -> Unit): IntegrityReport

    /** UI 只读查询：以下方法由 Repository 统一收口，界面不直接持有 FileDao */
    suspend fun packUrisSingle(
        uris: List<Uri>,
        category: String,
        baseName: String,
        onProgress: (Float) -> Unit,
    ): Result<File>

    suspend fun getDistinctCategories(): List<String>

    suspend fun getImportCountsByDay(): List<ImportDayCount>

    suspend fun getRecentImportDays(limit: Int): List<Int>

    suspend fun getSizesByCategory(category: String): List<Long>

    suspend fun countFilesMissingContentHash(
        perceptualPrefix: String,
        prefixLength: Int,
    ): Int

    suspend fun getFilesMissingContentHash(
        afterId: Long,
        perceptualPrefix: String,
        prefixLength: Int,
        limit: Int,
    ): List<FileEntity>

    suspend fun updateContentHash(
        relativePath: String,
        hash: String,
    )

    suspend fun getFilesByPaths(paths: List<String>): List<FileEntity>

    suspend fun getCountByCategory(category: String): Int

    suspend fun getFileByOffset(
        category: String,
        offset: Int,
    ): FileEntity?

    suspend fun getFilesByCategoryOnce(category: String): List<FileEntity>

    suspend fun upsert(entity: FileEntity)

    suspend fun upsertLocked(entity: FileEntity)

    suspend fun findDuplicateFiles(
        onProgress: (Float) -> Unit,
    ): List<DuplicateGroup>

    suspend fun findSimilarImages(
        onProgress: (Float) -> Unit,
    ): List<DuplicateGroup>

    suspend fun fullSyncDatabase(onProgress: (Float) -> Unit)

    suspend fun deleteByPaths(paths: List<String>)

    suspend fun deleteByPath(relativePath: String)

    suspend fun getNameSizesByCategory(category: String): List<NameSize>

    suspend fun exportApps(
        packageNames: List<String>,
        onProgress: (Int, Int, String, Long, Long) -> Unit,
    ): com.dhhxfggg.pjm.domain.util.ApkExporter.BackupOutcome

    suspend fun extractArchiveToCabinet(
        entity: FileEntity,
        password: String?,
    ): ArchiveCabinetExtractor.Outcome

    suspend fun extractArchiveEntryToCabinet(
        entity: FileEntity,
        entryPath: String,
        entryOrdinal: Int,
        explicitPassword: String?,
        savedPasswords: List<String>,
    ): ArchiveCabinetExtractor.Outcome
}
