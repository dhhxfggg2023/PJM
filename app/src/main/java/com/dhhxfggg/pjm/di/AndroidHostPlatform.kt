package com.dhhxfggg.pjm.di

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.webkit.MimeTypeMap
import com.dhhxfggg.pjm.data.db.AgentDao
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.agent.ActionJournal
import com.dhhxfggg.pjm.domain.agent.AiWorkspace
import com.dhhxfggg.pjm.domain.agent.host.ArchiveListingOutcome
import com.dhhxfggg.pjm.domain.agent.host.CabinetContent
import com.dhhxfggg.pjm.domain.agent.host.CabinetItem
import com.dhhxfggg.pjm.domain.agent.host.CabinetPage
import com.dhhxfggg.pjm.domain.agent.host.CabinetQueryParams
import com.dhhxfggg.pjm.domain.agent.host.DocOutcome
import com.dhhxfggg.pjm.domain.agent.host.HostKvFactory
import com.dhhxfggg.pjm.domain.agent.host.HostKvStore
import com.dhhxfggg.pjm.domain.agent.host.HostPlatform
import com.dhhxfggg.pjm.domain.agent.host.ImportOutcome
import com.dhhxfggg.pjm.domain.agent.host.KbOutcome
import com.dhhxfggg.pjm.domain.agent.host.OrganizeOutcome
import com.dhhxfggg.pjm.domain.agent.host.pageOfCabinetItems
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.tool.CabinetOrganizeTools
import com.dhhxfggg.pjm.domain.reader.BookLoadResult
import com.dhhxfggg.pjm.domain.reader.BookLoader
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.PjmResult
import com.dhhxfggg.pjm.domain.util.upsertLocked
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 生产环境的宿主能力平台适配器（M4 §6.8「薄适配层」）。
 *
 * 所有真实业务都委托给既有实现：查库走 FileDao，入库走 CabinetManager.digestFileToEntity，
 * 整理走 CabinetOrganizeTools，归档走 ArchiveBrowser/ArchiveCabinetExtractor，阅读走 BookLoader，
 * 知识库走 KnowledgeStore。这里不重抄任何入库/查重/下载逻辑。
 */
@Singleton
class AndroidHostPlatform
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
        private val agentDao: AgentDao,
        private val organizeTools: CabinetOrganizeTools,
        private val knowledgeStore: KnowledgeStore,
        private val kvStore: HostKvFactory,
    ) : HostPlatform {
        override suspend fun query(params: CabinetQueryParams): CabinetPage =
            withContext(Dispatchers.IO) {
                val ordered = ArrayList<Pair<Long, CabinetItem>>()
                var afterId = params.cursor
                while (ordered.size < params.limit + 1 && ordered.size < MAX_SCAN_ROWS) {
                    val chunk = fileDao.getFilesByQueryPage(params.category, params.nameContains, afterId, QUERY_CHUNK)
                    if (chunk.isEmpty()) break
                    for (entity in chunk) {
                        afterId = entity.id
                        if (entity.id <= params.cursor) continue
                        val item = entity.toCabinetItem()
                        if (item.matches(params)) ordered += entity.id to item
                    }
                    if (chunk.size < QUERY_CHUNK) break
                }
                pageOfCabinetItems(ordered, params)
            }

        override suspend fun findByPath(path: String): CabinetItem? = withContext(Dispatchers.IO) { fileDao.findByRelativePath(path)?.toCabinetItem() }

        override suspend fun readContent(
            path: String,
            maxBytes: Long,
        ): CabinetContent? =
            withContext(Dispatchers.IO) {
                val entity = fileDao.findByRelativePath(path) ?: return@withContext null
                val file = CabinetManager.getFileFromEntity(context, entity)
                if (!file.isFile) return@withContext null
                val limit = minOf(file.length(), maxBytes).coerceAtLeast(0L).toInt()
                val bytes =
                    FileInputStream(file).use { stream ->
                        val buffer = ByteArray(limit)
                        var offset = 0
                        while (offset < limit) {
                            val read = stream.read(buffer, offset, limit - offset)
                            if (read <= 0) break
                            offset += read
                        }
                        if (offset == limit) buffer else buffer.copyOf(offset)
                    }
                CabinetContent(name = entity.name, bytes = bytes)
            }

        override suspend fun importBytes(
            name: String,
            bytes: ByteArray,
            category: String?,
            tags: List<String>,
            skipIfDuplicate: Boolean,
        ): ImportOutcome =
            withContext(Dispatchers.IO) {
                val outcome =
                    runCatching {
                        ByteArrayInputStream(bytes).use { input ->
                            CabinetManager.digestFileToEntity(
                                context = context,
                                fileName = name,
                                inputStream = input,
                                expectedSize = bytes.size.toLong(),
                            )
                        }
                    }.getOrElse { return@withContext ImportOutcome(ok = false, error = it.message ?: "入库失败") }
                val entity =
                    when (outcome) {
                        is PjmResult.Failure -> return@withContext ImportOutcome(ok = false, error = outcome.message)
                        is PjmResult.Success -> outcome.data
                    }
                if (skipIfDuplicate) {
                    val dup = entity.contentHash?.let { agentDao.findByContentHash(it) }
                    if (dup != null) {
                        return@withContext ImportOutcome(
                            ok = true,
                            path = dup.relativePath,
                            name = dup.name,
                            category = dup.category,
                            size = dup.size,
                            duplicate = true,
                        )
                    }
                }
                val saved = if (category != null) entity.copy(category = category) else entity
                fileDao.upsertLocked(saved)
                if (tags.isNotEmpty()) organizeTools.manageTags(listOf(saved.relativePath), tags, emptyList())
                CabinetManager.triggerRefresh()
                ImportOutcome(
                    ok = true,
                    path = saved.relativePath,
                    name = saved.name,
                    category = saved.category,
                    size = saved.size,
                )
            }

        override suspend fun rename(
            path: String,
            newName: String,
        ): OrganizeOutcome =
            withContext(Dispatchers.IO) {
                val row = fileDao.findByRelativePath(path) ?: return@withContext OrganizeOutcome(ok = false, affected = 0, error = "资源柜中没有该文件")
                val batchId = UUID.randomUUID().toString()
                fileDao.updateDisplayName(path, newName)
                ActionJournal(agentDao).record(
                    batchId = batchId,
                    source = SOURCE_AGENT,
                    summary = "重命名 1 个文件为 $newName",
                    items =
                        listOf(
                            ActionJournal.Entry(
                                actionType = "RENAME",
                                targetPath = path,
                                beforeJson = row.name + "\u0001" + row.category,
                                afterJson = newName + "\u0001" + row.category,
                            ),
                        ),
                )
                OrganizeOutcome(ok = true, affected = 1, batchId = batchId)
            }

        override suspend fun moveCategory(
            paths: List<String>,
            category: String,
        ): OrganizeOutcome = organizeTools.moveCategory(paths, category).toOutcome()

        override suspend fun setTags(
            paths: List<String>,
            add: List<String>,
            remove: List<String>,
        ): OrganizeOutcome = organizeTools.manageTags(paths, add, remove).toOutcome()

        override suspend fun trash(paths: List<String>): OrganizeOutcome = organizeTools.trash(paths).toOutcome()

        override suspend fun archiveList(path: String): ArchiveListingOutcome =
            withContext(Dispatchers.IO) {
                val entity = fileDao.findByRelativePath(path) ?: return@withContext ArchiveListingOutcome(ok = false, error = "资源柜中没有该文件")
                val file = CabinetManager.getFileFromEntity(context, entity)
                when (val listing = ArchiveBrowser.list(file)) {
                    is ArchiveBrowser.Listing.Ok ->
                        ArchiveListingOutcome(ok = true, entries = listing.entries.map { it.path }, encrypted = listing.encrypted)
                    is ArchiveBrowser.Listing.Failed -> ArchiveListingOutcome(ok = false, error = listing.message)
                }
            }

        override suspend fun archiveExtract(
            path: String,
            entries: List<String>,
        ): OrganizeOutcome {
            val entity = fileDao.findByRelativePath(path) ?: return OrganizeOutcome(ok = false, affected = 0, error = "资源柜中没有该文件")
            if (entries.isEmpty()) {
                return when (val outcome = ArchiveCabinetExtractor.extractToCabinet(context, entity, fileDao, explicitPassword = null)) {
                    is ArchiveCabinetExtractor.Outcome.Success -> OrganizeOutcome(ok = true, affected = outcome.extractedCount)
                    is ArchiveCabinetExtractor.Outcome.NeedPassword -> OrganizeOutcome(ok = false, affected = 0, error = "压缩包需要密码")
                    is ArchiveCabinetExtractor.Outcome.WrongPassword -> OrganizeOutcome(ok = false, affected = 0, error = "压缩包密码错误")
                    is ArchiveCabinetExtractor.Outcome.Failed -> OrganizeOutcome(ok = false, affected = 0, error = outcome.message)
                }
            }
            var extracted = 0
            for (entry in entries) {
                when (val outcome = ArchiveCabinetExtractor.extractSingleEntryToCabinet(context, entity, entry, fileDao, explicitPassword = null, savedPasswords = emptyList())) {
                    is ArchiveCabinetExtractor.Outcome.Success -> extracted += outcome.extractedCount
                    is ArchiveCabinetExtractor.Outcome.NeedPassword -> return OrganizeOutcome(ok = extracted > 0, affected = extracted, error = "压缩包需要密码")
                    is ArchiveCabinetExtractor.Outcome.WrongPassword -> return OrganizeOutcome(ok = extracted > 0, affected = extracted, error = "压缩包密码错误")
                    is ArchiveCabinetExtractor.Outcome.Failed -> return OrganizeOutcome(ok = extracted > 0, affected = extracted, error = outcome.message)
                }
            }
            return OrganizeOutcome(ok = true, affected = extracted)
        }

        override suspend fun resolveCabinetFile(path: String): File? =
            withContext(Dispatchers.IO) {
                val entity = fileDao.findByRelativePath(path) ?: return@withContext null
                CabinetManager.getFileFromEntity(context, entity).takeIf { it.isFile }
            }

        override suspend fun extractDocText(
            file: File,
            maxChars: Int,
        ): DocOutcome =
            withContext(Dispatchers.IO) {
                when (val result = BookLoader.loadWithReason(file)) {
                    is BookLoadResult.Success -> {
                        val book = result.book
                        val full = book.paragraphs.joinToString("\n")
                        val truncated = full.length > maxChars
                        DocOutcome(ok = true, title = book.title, text = if (truncated) full.take(maxChars) else full, truncated = truncated)
                    }
                    is BookLoadResult.Failure -> DocOutcome(ok = false, error = describeBookFailure(result.reason))
                }
            }

        override suspend fun kbAddDoc(
            title: String,
            content: String,
            source: String,
        ): KbOutcome =
            runCatching { knowledgeStore.addDocument(title = title, text = content, source = source) }
                .fold(
                    onSuccess = { doc -> if (doc != null) KbOutcome(ok = true, id = doc.id) else KbOutcome(ok = false, error = "未能写入知识库（内容为空或切块失败）") },
                    onFailure = { KbOutcome(ok = false, error = it.message ?: "知识库写入失败") },
                )

        override suspend fun mediaInfo(path: String): Map<String, String> =
            withContext(Dispatchers.IO) {
                val entity = fileDao.findByRelativePath(path) ?: return@withContext emptyMap()
                val file = CabinetManager.getFileFromEntity(context, entity)
                if (!file.isFile) return@withContext emptyMap()
                val info = LinkedHashMap<String, String>()
                info["name"] = entity.name
                info["path"] = entity.relativePath
                info["category"] = entity.category
                info["sizeBytes"] = file.length().toString()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(entity.extension.lowercase()) ?: "application/octet-stream"
                info["mimeType"] = mime
                val isImage = mime.startsWith("image/") || entity.category == CabinetManager.CAT_IMAGES
                val isAv =
                    mime.startsWith("video/") ||
                        mime.startsWith("audio/") ||
                        entity.category == CabinetManager.CAT_VIDEOS ||
                        entity.category == CabinetManager.CAT_AUDIOS ||
                        entity.category == CabinetManager.CAT_BILI_VIDEOS
                if (isImage) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, options)
                    info["width"] = options.outWidth.toString()
                    info["height"] = options.outHeight.toString()
                    info["imageMime"] = options.outMimeType ?: mime
                } else if (isAv) {
                    val retriever = MediaMetadataRetriever()
                    runCatching {
                        retriever.setDataSource(file.absolutePath)
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.let { info["durationMs"] = it }
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.let { info["width"] = it }
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.let { info["height"] = it }
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.let { info["bitrate"] = it }
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.let { info["title"] = it }
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.let { info["artist"] = it }
                    }
                    runCatching { retriever.release() }
                }
                info
            }

        override suspend fun convertImage(
            path: String,
            maxWidth: Int,
            format: String,
            quality: Int,
        ): ByteArray? =
            withContext(Dispatchers.Default) {
                val entity = fileDao.findByRelativePath(path) ?: return@withContext null
                val file = CabinetManager.getFileFromEntity(context, entity)
                if (!file.isFile) return@withContext null
                val raw = runCatching { file.readBytes() }.getOrNull() ?: return@withContext null
                val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return@withContext null
                try {
                    val scaled =
                        if (decoded.width > maxWidth) {
                            val ratio = maxWidth.toFloat() / decoded.width
                            val height = (decoded.height * ratio).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(decoded, maxWidth, height, true)
                        } else {
                            decoded
                        }
                    val compress =
                        when (format.lowercase()) {
                            "png" -> Bitmap.CompressFormat.PNG
                            "webp" -> Bitmap.CompressFormat.WEBP
                            else -> Bitmap.CompressFormat.JPEG
                        }
                    val out = ByteArrayOutputStream()
                    val ok = scaled.compress(compress, quality.coerceIn(1, 100), out)
                    if (scaled !== decoded) scaled.recycle()
                    if (ok) out.toByteArray() else null
                } finally {
                    decoded.recycle()
                }
            }

        override fun workspaceFor(pluginId: String): AiWorkspace = AiWorkspace.forJob(context.filesDir, pluginId)

        override fun kvFor(pluginId: String): HostKvStore = kvStore.forPlugin(pluginId)

        private fun FileEntity.toCabinetItem(): CabinetItem =
            CabinetItem(
                path = relativePath,
                name = name,
                category = category,
                size = size,
                ext = extension,
                lastModified = lastModified,
            )

        private fun CabinetOrganizeTools.Result.toOutcome(): OrganizeOutcome = OrganizeOutcome(ok = ok, affected = affected, batchId = batchId, error = error)

        private fun describeBookFailure(reason: com.dhhxfggg.pjm.domain.reader.BookLoadFailure): String =
            when (reason) {
                com.dhhxfggg.pjm.domain.reader.BookLoadFailure.UNSUPPORTED_FORMAT -> "不支持的文档格式"
                com.dhhxfggg.pjm.domain.reader.BookLoadFailure.FILE_UNREADABLE -> "文件无法读取"
                com.dhhxfggg.pjm.domain.reader.BookLoadFailure.CORRUPTED -> "文档已损坏"
                com.dhhxfggg.pjm.domain.reader.BookLoadFailure.DRM_PROTECTED -> "文档有 DRM 保护"
                com.dhhxfggg.pjm.domain.reader.BookLoadFailure.FIXED_LAYOUT -> "固定版式文档暂不支持"
                com.dhhxfggg.pjm.domain.reader.BookLoadFailure.DECODE_FAILED -> "文本编码无法识别"
            }

        companion object {
            private const val QUERY_CHUNK = 200
            private const val MAX_SCAN_ROWS = 4000
            private const val SOURCE_AGENT = "chat"
        }
    }
