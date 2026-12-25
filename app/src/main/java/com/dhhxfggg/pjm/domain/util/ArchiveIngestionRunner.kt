package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File
import java.io.InputStream
import java.util.Arrays
import java.util.concurrent.atomic.AtomicInteger

/**
 * 已落盘压缩包的密码尝试与条目入库编排（从 [IngestionEngine] 拆出）。
 *
 * 规则：先试无密码，再试密码本；每次候选尝试前后记录「实体列表 + 失败计数」两个水位，
 * 失败时把本次新增产物 shred 并把失败计数退回水位，避免错密码解出的乱码或假失败污染最终结果。
 *
 * 「需要密码」异常（[SevenZipUtils.EncryptedArchiveException]）**向上抛出**，由调用方决定弹框重试
 * （导入路径）或就地提示重输（库内手动解压），绝不在这里吞成 `FAILED` 混淆成「压缩包损坏」。
 */
internal object ArchiveIngestionRunner {
    /** 一次压缩包解压入库所需的全部输入 */
    class Request(
        val context: Context,
        val file: File,
        val displayName: String,
        val format: SevenZipUtils.ArchiveFormat,
        val explicitPassword: CharArray?,
        val reportStatus: (String) -> Unit,
        val reportProgress: (Long) -> Unit,
        val entities: MutableList<FileEntity>,
        val fileDao: FileDao,
        val uriFailedCount: AtomicInteger,
        val passwordBook: ArchivePasswordBook = AndroidArchivePasswordBook(context),
    )

    /**
     * 对本地落盘的压缩包执行完整解压，把条目交给 [IngestionEngine.processRecursiveStream] 暂存。
     * 缺密码 / 密码错误时抛 [SevenZipUtils.EncryptedArchiveException]，由调用方负责弹密码框。
     */
    suspend fun processArchiveFile(req: Request): SevenZipUtils.ExtractOutcome {
        var autoUsedPassword: String? = null
        val outcome =
            extractWithRememberedPassword(
                context = req.context,
                file = req.file,
                displayName = req.displayName,
                format = req.format,
                explicitPassword = req.explicitPassword,
                onAutoPassword = { autoUsedPassword = it },
                onEntry = { entryName, inputStream ->
                    IngestionEngine.processRecursiveStream(
                        req.context,
                        entryName.substringAfterLast('/'),
                        inputStream,
                        req.entities,
                        req.fileDao,
                        req.reportStatus,
                        req.uriFailedCount,
                        1,
                    )
                },
                reportStatus = req.reportStatus,
                reportProgress = req.reportProgress,
                entities = req.entities,
                failedCounter = req.uriFailedCount,
                passwordBook = req.passwordBook,
            )
        if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
            autoUsedPassword?.let { pwd ->
                req.passwordBook.touch(pwd)
                CabinetManager.notifyResult(OperationResult.AutoPasswordUsed(req.displayName, pwd.length))
            }
        }
        return outcome
    }

    /**
     * 先试无密码，再试密码本候选。
     *
     * @param entities 本次尝试的暂存实体列表；失败时会回滚到尝试前的 size 并物理 shred 新增文件
     * @param failedCounter 条目处理失败计数器；失败时会回滚到尝试前的数值
     * @param passwordBook 密码本；仅当密码确实用于解开加密内容时才 `remember`
     */
    internal suspend fun extractWithRememberedPassword(
        context: Context,
        file: File,
        displayName: String,
        format: SevenZipUtils.ArchiveFormat,
        explicitPassword: CharArray?,
        onAutoPassword: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
        reportStatus: (String) -> Unit = {},
        reportProgress: (Long) -> Unit = {},
        entities: MutableList<FileEntity>? = null,
        failedCounter: AtomicInteger? = null,
        passwordBook: ArchivePasswordBook = AndroidArchivePasswordBook(context),
    ): SevenZipUtils.ExtractOutcome {
        val encrypted =
            try {
                SevenZipUtils.sniffFormatOfFile(file) ?: format
            } catch (_: Throwable) {
                format
            }
        val extractWith: suspend (CharArray?) -> SevenZipUtils.ExtractOutcome = { chars ->
            SevenZipUtils.extractArchiveFile(
                context = context,
                file = file,
                displayName = displayName,
                format = format,
                password = chars,
                onStatus = reportStatus,
                onProgress = reportProgress,
                onEntry = onEntry,
            )
        }
        if (explicitPassword != null) {
            // 必须记录进入本次尝试前的真实水位，不能硬编码 0：
            // 若调用方传入的列表里已有其他包的产物，密码失败只回滚本次新增的部分。
            val attemptEntityMark = entities?.size ?: 0
            val attemptFailedMark = failedCounter?.get() ?: 0
            val outcome =
                try {
                    extractWith(explicitPassword)
                } catch (e: SevenZipUtils.EncryptedArchiveException) {
                    rollbackAttempt(context, entities, failedCounter, attemptEntityMark, attemptFailedMark)
                    throw e
                }
            if (outcome != SevenZipUtils.ExtractOutcome.EXTRACTED) {
                rollbackAttempt(context, entities, failedCounter, attemptEntityMark, attemptFailedMark)
            }
            // 只有「内容确实带加密」的包才值得记住密码：明文 7z / RAR / zip 忽略密码解开，绝不能误记
            if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED && isContentEncrypted(file, format, explicitPassword)) {
                passwordBook.remember(String(explicitPassword))
            }
            return outcome
        }
        val plainEntityMark = entities?.size ?: 0
        val plainFailedMark = failedCounter?.get() ?: 0
        val plain =
            try {
                extractWith(null)
            } catch (_: SevenZipUtils.EncryptedArchiveException) {
                rollbackAttempt(context, entities, failedCounter, plainEntityMark, plainFailedMark)
                val rawCandidates = passwordBook.candidates()
                if (rawCandidates.isEmpty()) throw SevenZipUtils.EncryptedArchiveException(displayName)
                // 7z 先用 8KB 快速探针预筛候选（基于已落盘文件，零 provider 开销）
                val candidates =
                    if (encrypted == SevenZipUtils.ArchiveFormat.SEVEN_Z && rawCandidates.size > 1) {
                        SevenZipEntryExtractor.prefilterCandidatesForFile(file, displayName, rawCandidates)
                    } else {
                        rawCandidates
                    }
                return tryPasswordCandidates(
                    context = context,
                    archiveName = displayName,
                    candidates = candidates,
                    entities = entities,
                    failedCounter = failedCounter,
                    onAutoPassword = onAutoPassword,
                    extract = extractWith,
                )
            }
        // 明文尝试返回非「需要密码」的结局（如 NOT_AN_ARCHIVE / FAILED）直接如实交回，不拿密码本白试
        return plain
    }

    /** 判断压缩包内是否真的有加密条目（而非只看文件扩展名） */
    private fun isContentEncrypted(
        file: File,
        format: SevenZipUtils.ArchiveFormat,
        password: CharArray,
    ): Boolean =
        runCatching {
            when (ArchiveFormatSniffer.sniffOrNull(file) ?: format) {
                SevenZipUtils.ArchiveFormat.ZIP -> archiveLooksEncrypted(file)
                SevenZipUtils.ArchiveFormat.SEVEN_Z -> {
                    val b =
                        org.apache.commons.compress.archivers.sevenz.SevenZFile
                            .builder()
                            .setFile(file)
                    if (password.isNotEmpty()) b.setPassword(password)
                    b.get().use { sz ->
                        var entry = sz.nextEntry
                        var anyEncrypted = false
                        while (entry != null && !anyEncrypted) {
                            if (entry.contentMethods?.any { it.method == org.apache.commons.compress.archivers.sevenz.SevenZMethod.AES256SHA256 } == true) {
                                anyEncrypted = true
                            }
                            entry = sz.nextEntry
                        }
                        anyEncrypted
                    }
                }
                SevenZipUtils.ArchiveFormat.RAR ->
                    com.github.junrar
                        .Archive(file, null as String?)
                        .use { archive -> archive.isPasswordProtected }
                else -> false
            }
        }.getOrDefault(false)

    private fun archiveLooksEncrypted(file: File): Boolean {
        val format = ArchiveFormatSniffer.sniffOrNull(file) ?: return false
        if (format != SevenZipUtils.ArchiveFormat.ZIP) return false
        return runCatching {
            org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(file).setUseUnicodeExtraFields(false).get().use { z ->
                ZipCharsetProbe.needsPassword(z)
            }
        }.getOrDefault(false)
    }

    private fun rollbackAttempt(
        context: Context,
        entities: MutableList<FileEntity>?,
        failedCounter: AtomicInteger?,
        entityMark: Int,
        failedMark: Int,
    ) {
        entities?.let { list ->
            if (list.size > entityMark) {
                IngestionEngine.shredEntities(context, list.subList(entityMark, list.size).toList())
                while (list.size > entityMark) {
                    list.removeAt(list.size - 1)
                }
            }
        }
        if (failedCounter != null && failedCounter.get() > failedMark) {
            failedCounter.set(failedMark)
        }
    }

    /**
     * 逐个尝试候选密码：每次失败（抛 `EncryptedArchiveException` 或返回非 `EXTRACTED`）
     * 都回滚本次写盘实体与失败计数；`FAILED` 不再无条件中断后续候选（不同密码下失败原因不同）。
     */
    internal suspend fun tryPasswordCandidates(
        context: Context,
        archiveName: String,
        candidates: List<String>,
        entities: MutableList<FileEntity>?,
        onAutoPassword: (String) -> Unit,
        failedCounter: AtomicInteger? = null,
        extract: suspend (CharArray) -> SevenZipUtils.ExtractOutcome,
    ): SevenZipUtils.ExtractOutcome {
        var lastNonExtracted = SevenZipUtils.ExtractOutcome.FAILED
        var lastWasPasswordError = false
        candidates.forEachIndexed { index, candidate ->
            val chars = candidate.toCharArray()
            val attemptMark = entities?.size ?: 0
            val failedMark = failedCounter?.get() ?: 0
            try {
                val outcome = extract(chars)
                if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
                    onAutoPassword(candidate)
                    return outcome
                }
                lastNonExtracted = outcome
                lastWasPasswordError = false
            } catch (e: SevenZipUtils.EncryptedArchiveException) {
                lastWasPasswordError = true
            } finally {
                Arrays.fill(chars, '0')
            }
            rollbackAttempt(context, entities, failedCounter, attemptMark, failedMark)
            if (index == candidates.lastIndex) {
                if (!lastWasPasswordError) return lastNonExtracted
                throw SevenZipUtils.EncryptedArchiveException(archiveName)
            }
        }
        return lastNonExtracted
    }
}
