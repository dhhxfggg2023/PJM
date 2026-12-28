package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * 入库引擎的压缩包/分卷分支协作者（从 [IngestionEngine] 拆出，保持其行数只减不增）。
 *
 * 处理单个非 `.pjm` 的普通 URI 在「开启自动解压」时的完整分支：
 * - content:// 只物化一次到 `filesDir`（失败自清临时文件）；密码重试全在本地副本上跑；
 * - 需要密码/密码错误 → 返回 [Outcome.NeedPassword]，由外层撤销 PENDING、发带真实 URI 的 `PasswordRequired`；
 * - 解压失败 → 回滚本 URI 全部产物并返回 [Outcome.Failed]，绝不把原压缩包塞进「其他」；
 * - 空压缩包（0 条目）→ 返回 [Outcome.EmptyArchive]，不把空原包当普通文件塞进「其他」；
 * - 名字像压缩包但内容不是（`NOT_AN_ARCHIVE`）→ 直接读**本地已物化副本**按普通文件入库，绝不二次读 provider。
 */
internal object IngestionArchiveHelper {
    sealed interface Outcome {
        /** 需要继续走提交阶段（uriEntities 已有条目，或尚未处理的普通文件） */
        data object Continue : Outcome

        data class NeedPassword(
            val isWrongPassword: Boolean = false,
        ) : Outcome

        data object Failed : Outcome

        /** 压缩包正常解开但 0 个文件条目：不入库原包，直接收尾 */
        data object EmptyArchive : Outcome
    }

    suspend fun processNonPjmUri(
        context: Context,
        uri: Uri,
        name: String,
        isAutoExtractEnabled: Boolean,
        passwordChars: CharArray?,
        uriEntities: MutableList<FileEntity>,
        fileDao: FileDao,
        uriFailedCount: AtomicInteger,
        reportStatus: (String) -> Unit,
        reportProgress: (Long) -> Unit,
        /** 读取/物化阶段（把 content:// 拷到本地或合并分卷）上报的源字节数；默认并入 [reportProgress] 保持旧调用兼容。 */
        reportPrepareProgress: (Long) -> Unit = reportProgress,
    ): Outcome {
        val autoExtract = FileUtils.isArchiveFile(name) && isAutoExtractEnabled
        if (autoExtract) {
            val r =
                tryAutoExtractArchive(
                    context,
                    uri,
                    name,
                    passwordChars,
                    uriEntities,
                    fileDao,
                    uriFailedCount,
                    reportStatus,
                    reportProgress,
                    reportPrepareProgress,
                )
            if (r != Outcome.Continue) return r
        }
        // 普通文件（或未开自动解压、或本地回退尚未消费）走常规流式入库
        if (uriEntities.isEmpty() && uriFailedCount.get() == 0) {
            reportStatus(context.getString(R.string.status_ingesting_file, name))
            context.contentResolver.openInputStream(uri)?.use { input ->
                IngestionEngine.processRecursiveStream(
                    context,
                    name,
                    ProgressInputStream(input, reportProgress),
                    uriEntities,
                    fileDao,
                    reportStatus,
                    uriFailedCount,
                    0,
                )
            }
        }
        return Outcome.Continue
    }

    private suspend fun tryAutoExtractArchive(
        context: Context,
        uri: Uri,
        name: String,
        passwordChars: CharArray?,
        uriEntities: MutableList<FileEntity>,
        fileDao: FileDao,
        uriFailedCount: AtomicInteger,
        reportStatus: (String) -> Unit,
        reportProgress: (Long) -> Unit,
        reportPrepareProgress: (Long) -> Unit,
    ): Outcome {
        reportStatus(context.getString(R.string.status_extracting, name))
        var materializedLocal: File? = null
        try {
            val localFile =
                if (uri.scheme == "content") {
                    SevenZipUtils.materializeForReuse(context, uri, name, reportPrepareProgress).also { materializedLocal = it }
                } else {
                    uri.path?.let { File(it) }?.takeIf { it.isFile }
                }
            if (localFile == null) {
                IngestionEngine.shredEntities(context, uriEntities)
                uriEntities.clear()
                uriFailedCount.set(0)
                PjmLogger.e("IngestionEngine", "本地压缩包不可读，未入库: $name")
                reportStatus(context.getString(R.string.status_archive_failed_no_store, name))
                return Outcome.Failed
            }
            val format = ArchiveFormatSniffer.resolve(localFile, name)
            val outcome =
                try {
                    ArchiveIngestionRunner.processArchiveFile(
                        ArchiveIngestionRunner.Request(
                            context = context,
                            file = localFile,
                            displayName = name,
                            format = format,
                            explicitPassword = passwordChars,
                            reportStatus = reportStatus,
                            reportProgress = reportProgress,
                            entities = uriEntities,
                            fileDao = fileDao,
                            uriFailedCount = uriFailedCount,
                        ),
                    )
                } catch (e: SevenZipUtils.EncryptedArchiveException) {
                    IngestionEngine.shredEntities(context, uriEntities)
                    uriEntities.clear()
                    uriFailedCount.set(0)
                    reportStatus(context.getString(R.string.status_archive_password_required, name))
                    return Outcome.NeedPassword(isWrongPassword = passwordChars != null)
                }

            return when (outcome) {
                SevenZipUtils.ExtractOutcome.EXTRACTED -> {
                    if (uriEntities.isEmpty() && uriFailedCount.get() == 0) {
                        reportStatus(context.getString(R.string.status_archive_empty, name))
                        Outcome.EmptyArchive
                    } else {
                        Outcome.Continue
                    }
                }
                SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE -> {
                    // 名字像压缩包但内容不是：回滚空壳，直接从本地副本（或本地原文件）读普通文件入库，不碰 provider
                    IngestionEngine.shredEntities(context, uriEntities)
                    uriEntities.clear()
                    uriFailedCount.set(0)
                    val localSource = materializedLocal ?: localFile
                    reportStatus(context.getString(R.string.status_ingesting_file, name))
                    localSource.inputStream().use { localIn ->
                        IngestionEngine.processRecursiveStream(
                            context,
                            name,
                            ProgressInputStream(localIn, reportProgress),
                            uriEntities,
                            fileDao,
                            reportStatus,
                            uriFailedCount,
                            0,
                        )
                    }
                    Outcome.Continue
                }
                SevenZipUtils.ExtractOutcome.FAILED -> {
                    IngestionEngine.shredEntities(context, uriEntities)
                    uriEntities.clear()
                    uriFailedCount.set(0)
                    PjmLogger.e("IngestionEngine", "压缩包解压失败，未入库: $name")
                    reportStatus(context.getString(R.string.status_archive_failed_no_store, name))
                    Outcome.Failed
                }
            }
        } finally {
            materializedLocal?.let { CabinetManager.shredFile(it) }
        }
    }

    /** 分卷集合里的一组成员：按卷序排好的「卷号 → URI」 */
    class SplitUnit(
        val group: SplitArchiveSet.Group,
        val parts: List<Pair<Int, Uri>>,
        val displayName: String,
    ) {
        val leaderUri: Uri get() = parts.first().second
    }

    class SplitUnitResult(
        val entities: List<FileEntity>,
        val failed: Int,
        val deletableUris: List<Uri>,
    )

    fun planSplitUnits(
        context: Context,
        uris: List<Uri>,
    ): Map<Uri, SplitUnit> {
        if (uris.size < 2) return emptyMap()
        val names = uris.map { runCatching { FileUtils.getFileName(context, it) }.getOrDefault("") }
        if (names.any { it.isEmpty() }) return emptyMap()
        val groups = SplitArchiveSet.groups(names).filter { it.complete }
        if (groups.isEmpty()) return emptyMap()
        val result = HashMap<Uri, SplitUnit>()
        groups.forEach { group ->
            val parts = group.members.mapIndexed { i, member -> group.indexes[i] to uris[member] }
            val display =
                when (group.style) {
                    SplitArchiveSet.Style.NUMERIC_SUFFIX -> group.base
                    SplitArchiveSet.Style.PKZIP_SPAN -> group.base + ".zip"
                    SplitArchiveSet.Style.RAR_PART -> group.base + ".rar"
                }
            val unit = SplitUnit(group, parts, display)
            parts.forEach { (_, u) -> result[u] = unit }
        }
        return result
    }

    suspend fun ingestSplitUnit(
        context: Context,
        unit: SplitUnit,
        fileDao: FileDao,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        /** 合并分卷（把各卷拼到临时文件）阶段上报的读取字节数；默认并入 [onProgress]。 */
        onPrepareProgress: (Long) -> Unit = onProgress,
        /** 解压/解密/回退读取阶段上报的处理字节数；默认并入 [onProgress]。 */
        onProcessProgress: (Long) -> Unit = onProgress,
    ): SplitUnitResult {
        val entities = mutableListOf<FileEntity>()
        val failed = AtomicInteger(0)
        val partUris = unit.parts.map { it.second }
        onStatus(context.getString(R.string.status_joining_volumes, unit.displayName))
        val outcome =
            SplitArchiveReader.extract(
                context = context,
                group = unit.group,
                parts = unit.parts,
                onStatus = onStatus,
                onProgress = onProgress,
                onCopyProgress = onPrepareProgress,
                onExtractProgress = onProcessProgress,
            ) { entryName, inputStream ->
                IngestionEngine.processRecursiveStream(
                    context,
                    entryName.substringAfterLast('/'),
                    inputStream,
                    entities,
                    fileDao,
                    onStatus,
                    failed,
                    1,
                )
            }
        if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
            return SplitUnitResult(entities, failed.get(), partUris)
        }
        IngestionEngine.shredEntities(context, entities)
        entities.clear()
        if (outcome == SevenZipUtils.ExtractOutcome.FAILED) {
            failed.incrementAndGet()
            onStatus(context.getString(R.string.status_archive_failed, unit.displayName))
        }
        partUris.forEach { partUri ->
            val partName = runCatching { FileUtils.getFileName(context, partUri) }.getOrDefault("volume")
            onStatus(context.getString(R.string.status_ingesting_file, partName))
            context.contentResolver.openInputStream(partUri)?.use { input ->
                IngestionEngine.processRecursiveStream(
                    context,
                    partName,
                    ProgressInputStream(input, onProcessProgress),
                    entities,
                    fileDao,
                    onStatus,
                    failed,
                    0,
                )
            }
        }
        return SplitUnitResult(entities, failed.get(), partUris)
    }

    private class ProgressInputStream(
        private val input: java.io.InputStream,
        private val onBytes: (Long) -> Unit,
    ) : java.io.FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) onBytes(1L) }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = super.read(b, off, len).also { if (it > 0) onBytes(it.toLong()) }
    }
}
