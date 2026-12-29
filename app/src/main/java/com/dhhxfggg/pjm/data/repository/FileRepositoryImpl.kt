package com.dhhxfggg.pjm.data.repository

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ImportDayCount
import com.dhhxfggg.pjm.data.db.NameSize
import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.AudioLabeler
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetNaming
import com.dhhxfggg.pjm.domain.util.DuplicateGroup
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.IngestionEngine
import com.dhhxfggg.pjm.domain.util.IngestionSummary
import com.dhhxfggg.pjm.domain.util.IntegrityReport
import com.dhhxfggg.pjm.domain.util.upsertLocked
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * [FileRepository] 的实现：在 Room 索引与资源柜磁盘文件之间做协调。
 *
 * ### 数据流
 * 1. 初始化：[initialize] 启动时经 [CabinetManager] 做一次全盘扫描，对齐磁盘与数据库。
 * 2. 入库：[storeFiles] 与 [packAndEncrypt] 交给 [IngestionEngine] 完成搬运与加密，再写入 [FileDao]。
 * 3. 响应式更新：界面一律经 [Flow]（如 [allFiles]）读取，数据库是唯一数据来源。
 * 4. 背压：批量操作会连续触发多次失效通知，列表流按用途分别用 conflate 或 buffer 收敛。
 */
@Singleton
class FileRepositoryImpl
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
        private val takeoverJobDao: TakeoverJobDao,
    ) : FileRepository {
        // 各分类上次随机选中的文件 id：封面刷新时避免连续两次取到同一张
        private val lastRandomFileId = ConcurrentHashMap<String, Long>()

        // 列表流用 conflate 而非 buffer：一次批量删除会触发 N 次 InvalidationTracker 通知，
        // 每份都要完整物化一遍列表；buffer 只移除背压、中间态一份不少，conflate 只保留最新一份。
        //
        // 不再接 distinctUntilChanged（#15）：conflate 已经把中间态收敛掉，
        // 而 distinctUntilChanged 要对整表做 O(n) 逐字段深比较
        // （几万条 data class，每次列表发射都走一遍）—— 收益为零、代价很大。

        override val allFiles: Flow<List<FileEntity>> =
            fileDao
                .getAllFiles()
                .conflate()

        override val categoryCounts: Flow<Map<String, Int>> =
            fileDao
                .getCategoryCountsFlow()
                .buffer(8)

        override val categorySizes: Flow<Map<String, Long>> =
            fileDao
                .getCategorySizesFlow()
                .buffer(8)

        override val totalSize: Flow<Long> =
            fileDao
                .getTotalSizeFlow()
                .map { it ?: 0L }
                .buffer(8)

        // 分类列表是体积最大的快照，批量变更时同样只保留最新一份（#15 同理去掉深比较）
        override fun getFilesByCategory(category: String): Flow<List<FileEntity>> = fileDao.getFilesByCategory(category).conflate()

        override suspend fun getFilesByQueryPage(
            category: String,
            nameFilter: String,
            afterId: Long,
            limit: Int,
        ): List<FileEntity> = fileDao.getFilesByQueryPage(category, nameFilter, afterId, limit)

        override suspend fun countFilesByQuery(
            category: String,
            nameFilter: String,
        ): Int = fileDao.countFilesByQuery(category, nameFilter)

        override fun getFilesByCategoryAndSizeRange(
            category: String,
            minSize: Long,
            maxSize: Long,
        ): Flow<List<FileEntity>> = fileDao.getFilesByCategoryAndSizeRange(category, minSize, maxSize).conflate()

        override suspend fun deleteFile(entity: FileEntity) {
            CabinetManager.deleteFile(context, entity.relativePath, fileDao)
        }

        override suspend fun deleteFiles(entities: List<FileEntity>) {
            val paths = entities.map { it.relativePath }
            CabinetManager.deleteFiles(context, paths, fileDao)
        }

        override suspend fun initialize(onProgress: (Float) -> Unit) {
            CabinetManager.fullSyncDatabase(context, fileDao, onProgress)
        }

        override suspend fun syncDatabase() {
            CabinetManager.fullSyncDatabase(context, fileDao)
        }

        override suspend fun totalFileCount(): Long = fileDao.getTotalFileCount()

        override suspend fun updateDisplayName(
            relativePath: String,
            name: String,
        ) {
            if (name.isBlank()) return
            fileDao.updateDisplayName(relativePath, name.trim())
        }

        override suspend fun getRandomFileByCategory(category: String): FileEntity? {
            // 随机性按记录数计算，不按 id 区间：id 存在大空洞的分类（大量删除后）
            // 会让「随机 id 下界 + id>= 定位」频繁落空并回退到首条，封面看起来始终不变。
            //
            // 性能：offset 版是 O(n) 扫描，因此当 id 区间未被删出大空洞（span <= count*4，
            // 平均空洞 <= 4）时改用键集游标随机起点，O(log n) 且分布仍均匀；
            // 空洞过大时退回 offset 方案，保证随机性不退化。
            val count = fileDao.getCountByCategory(category)
            if (count <= 0) return null
            val minId = fileDao.getMinIdByCategory(category)
            val maxId = fileDao.getMaxIdByCategory(category)
            if (minId != null && maxId != null && maxId > minId && maxId - minId <= count * 4L) {
                val picked = pickByCursor(category, count, minId, maxId) ?: return null
                lastRandomFileId[category] = picked.id
                return picked
            }
            var offset = Random.nextInt(count)
            val lastId = lastRandomFileId[category]
            // 同一 offset 只查一次（#18）：
            // 判断「是不是上次那条」和取结果用的是同一条查询，
            // 一次查询的结果即可同时用于两件事，不必再查第二次。
            var picked = fileDao.getFileByOffset(category, offset)
            if (picked != null && lastId != null && count > 1 && picked.id == lastId) {
                // 恰好是上次那条：顺移一条
                offset = (offset + 1) % count
                picked = fileDao.getFileByOffset(category, offset)
            }
            picked = picked ?: return null
            lastRandomFileId[category] = picked.id
            return picked
        }

        /**
         * 键集游标抽一张：在分类的 id 区间内随机取起点，返回 id >= 起点的第一条。
         *
         * 命中的若正好是上次那条，则取其下一条；已到尾部时绕回分类最小 id。
         */
        private suspend fun pickByCursor(
            category: String,
            count: Int,
            minId: Long,
            maxId: Long,
        ): FileEntity? {
            val start = minId + Random.nextLong(maxId - minId + 1)
            val first =
                fileDao.getFirstFileAtOrAfterId(category, start)
                    ?: fileDao.getFirstFileAtOrAfterId(category, minId)
                    ?: return null
            if (count <= 1) return first
            val lastId = lastRandomFileId[category]
            if (lastId == null || first.id != lastId) return first
            return fileDao.getFirstFileAtOrAfterId(category, first.id + 1)
                ?: fileDao.getFirstFileAtOrAfterId(category, minId)
        }

        /**
         * 音频库改名：把显示名仍是磁盘 UUID 的条目换成标签标题。
         *
         * 磁盘文件从不重命名，只改数据库里的显示名。
         */
        override suspend fun backfillAudioNames() {
            val audios = runCatching { fileDao.getFilesByCategoryOnce(CabinetManager.CAT_AUDIOS) }.getOrDefault(emptyList())
            if (audios.isEmpty()) return
            var changed = 0
            // 逐条开文件读标签是重 IO：音频上万条时全程不可中断（#16）。
            // 每条之前检查一次取消状态，用户中途离开时立刻停手，
            // 不再把剩下的文件一个个读完。
            for (entity in audios) {
                currentCoroutineContext().ensureActive()
                // 已有可读名就跳过；哈希/UUID/纯数字这类机器名一律按「没有名字」处理
                if (!FileUtils.isMachineName(entity)) continue
                val file = runCatching { CabinetManager.getFileFromEntity(context, entity) }.getOrNull() ?: continue
                if (!file.exists() || file.length() <= 0L) continue
                val newName =
                    AudioLabeler.resolve(
                        rawName = entity.name,
                        title = AudioLabeler.readTitle(file),
                        extension = entity.extension,
                        isMachineName = { FileUtils.isMachineNameText(it) },
                    )
                // 解析不出标签时 resolve 会原样返回旧名，此时没有可写的更新
                if (newName == entity.name) continue
                runCatching { fileDao.updateDisplayName(entity.relativePath, newName) }.onSuccess { changed++ }
            }
        }

        override suspend fun getCoverFile(
            category: String,
            daySeed: Int?,
        ): FileEntity? {
            if (daySeed == null) return getRandomFileByCategory(category)
            val count = fileDao.getCountByCategory(category)
            if (count <= 0) return null
            // 日期种子与分类名共同决定 offset：同一天稳定同一张，跨天自动更换
            val offset = Math.floorMod(daySeed * 31 + category.hashCode(), count)
            // 把 offset 按 id 区间比例换算成键集起点，避免 OFFSET 逐行扫描；
            // 同一天仍稳定映射到同一条，id 空洞过大时退回 offset 方案。
            val minId = fileDao.getMinIdByCategory(category)
            val maxId = fileDao.getMaxIdByCategory(category)
            if (minId != null && maxId != null && maxId > minId && maxId - minId <= count * 8L) {
                val span = maxId - minId + 1
                val start = minId + (offset.toLong() * span / count).coerceIn(0L, span - 1)
                return fileDao.getFirstFileAtOrAfterId(category, start)
                    ?: fileDao.getFirstFileAtOrAfterId(category, minId)
            }
            return fileDao.getFileByOffset(category, offset)
        }

        override suspend fun getLatestFileByCategory(category: String): FileEntity? = fileDao.getLatestFileByCategory(category)

        override suspend fun storeFiles(
            uris: List<Uri>,
            password: String?,
            onStatus: (String) -> Unit,
            onProgress: (Float) -> Unit,
            onUnsupported: (Uri, String) -> Unit,
        ): IngestionSummary =
            IngestionEngine.store(
                context = context,
                uris = uris,
                password = password,
                fileDao = fileDao,
                onStatus = onStatus,
                onProgress = onProgress,
                onUnsupported = onUnsupported,
                takeoverJobDao = takeoverJobDao,
            )

        override suspend fun packAndEncrypt(
            uris: List<Uri>,
            onProgress: (Float) -> Unit,
        ): Result<Int> {
            // 时间戳精确到毫秒：同一秒内两次打包不会生成同名容器而互相覆盖
            val baseName = "Pack_" + CabinetNaming.readableTimestamp()
            return CabinetManager.packUrisWithSplitting(
                context = context,
                uris = uris,
                category = "pjm",
                baseName = baseName,
                fileDao = fileDao,
                onProgress = onProgress,
            )
        }

        override suspend fun getNextCabinetPath(
            category: String,
            originalName: String,
        ): File = CabinetManager.getNextCabinetPath(context, category, originalName)

        override suspend fun extractPjmToCabinet(entity: FileEntity) {
            CabinetManager.extractPjmToCabinet(context, entity, fileDao)
        }

        override suspend fun getFileByPath(relativePath: String): FileEntity? = fileDao.findByRelativePath(relativePath)

        override suspend fun getFileByName(name: String): FileEntity? = fileDao.findFirstByName(name)

        override suspend fun performIntegrityCheck(onProgress: (Float) -> Unit): IntegrityReport = CabinetManager.checkIntegrity(context, fileDao, onProgress)

        override suspend fun packUrisSingle(
            uris: List<Uri>,
            category: String,
            baseName: String,
            onProgress: (Float) -> Unit,
        ): Result<File> = CabinetManager.packUrisSingle(context, uris, category, baseName, fileDao, onProgress)

        override suspend fun getDistinctCategories(): List<String> = fileDao.getDistinctCategories()

        override suspend fun getImportCountsByDay(): List<ImportDayCount> = fileDao.getImportCountsByDay()

        override suspend fun getRecentImportDays(limit: Int): List<Int> = fileDao.getRecentImportDays(limit)

        override suspend fun getSizesByCategory(category: String): List<Long> = fileDao.getSizesByCategory(category)

        override suspend fun countFilesMissingContentHash(
            perceptualPrefix: String,
            prefixLength: Int,
        ): Int = fileDao.countFilesMissingContentHash(perceptualPrefix, prefixLength)

        override suspend fun getFilesMissingContentHash(
            afterId: Long,
            perceptualPrefix: String,
            prefixLength: Int,
            limit: Int,
        ): List<FileEntity> = fileDao.getFilesMissingContentHash(afterId, perceptualPrefix, prefixLength, limit)

        override suspend fun updateContentHash(
            relativePath: String,
            hash: String,
        ) = fileDao.updateContentHash(relativePath, hash)

        override suspend fun getFilesByPaths(paths: List<String>): List<FileEntity> = fileDao.getFilesByPaths(paths)

        override suspend fun getCountByCategory(category: String): Int = fileDao.getCountByCategory(category)

        override suspend fun getFileByOffset(
            category: String,
            offset: Int,
        ): FileEntity? = fileDao.getFileByOffset(category, offset)

        override suspend fun getFilesByCategoryOnce(category: String): List<FileEntity> = fileDao.getFilesByCategoryOnce(category)

        override suspend fun upsert(entity: FileEntity) = fileDao.upsert(entity)

        override suspend fun upsertLocked(entity: FileEntity) = fileDao.upsertLocked(entity)

        override suspend fun findDuplicateFiles(
            onProgress: (Float) -> Unit,
        ): List<DuplicateGroup> = CabinetManager.findDuplicateFiles(context, fileDao, onProgress)

        override suspend fun findSimilarImages(
            onProgress: (Float) -> Unit,
        ): List<DuplicateGroup> = CabinetManager.findSimilarImages(context, fileDao, onProgress)

        override suspend fun fullSyncDatabase(onProgress: (Float) -> Unit) = CabinetManager.fullSyncDatabase(context, fileDao, onProgress)

        override suspend fun deleteByPaths(paths: List<String>) = CabinetManager.deleteFiles(context, paths, fileDao)

        override suspend fun deleteByPath(relativePath: String) = CabinetManager.deleteFile(context, relativePath, fileDao)

        override suspend fun getNameSizesByCategory(category: String): List<NameSize> = fileDao.getNameSizesByCategory(category)

        override suspend fun exportApps(
            packageNames: List<String>,
            onProgress: (Int, Int, String, Long, Long) -> Unit,
        ): com.dhhxfggg.pjm.domain.util.ApkExporter.BackupOutcome =
            com.dhhxfggg.pjm.domain.util.ApkExporter
                .exportApps(context, packageNames, fileDao, onProgress)

        override suspend fun extractArchiveToCabinet(
            entity: FileEntity,
            password: String?,
        ): ArchiveCabinetExtractor.Outcome =
            com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
                .extractToCabinet(context, entity, fileDao, password)

        override suspend fun extractArchiveEntryToCabinet(
            entity: FileEntity,
            entryPath: String,
            entryOrdinal: Int,
            explicitPassword: String?,
            savedPasswords: List<String>,
        ): ArchiveCabinetExtractor.Outcome =
            com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor.extractSingleEntryToCabinet(
                context = context,
                entity = entity,
                entryPath = entryPath,
                fileDao = fileDao,
                entryOrdinal = entryOrdinal,
                explicitPassword = explicitPassword,
                savedPasswords = savedPasswords,
            )
    }
