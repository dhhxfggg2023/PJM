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
 * 规则：先试无密码，再试密码本；每次失败清掉本次写盘产物，避免 7z 错密码解出的乱码混入。
 */
internal object ArchiveIngestionRunner {
    /** 一次压缩包解压入库所需的全部输入（避免超长参数列表） */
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
    )

    /**
     * 对一个已落盘的压缩包执行完整解压，并把条目交给 [IngestionEngine.processRecursiveStream] 入库。
     * 需要密码时弹出密码框并返回 [SevenZipUtils.ExtractOutcome.FAILED]（不入库、不误报成功）。
     */
    suspend fun processArchiveFile(req: Request): SevenZipUtils.ExtractOutcome =
        try {
            var autoUsedPassword: String? = null
            val outcome =
                extractWithRememberedPassword(
                    req,
                    { autoUsedPassword = it },
                    { entryName, inputStream ->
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
                )
            if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
                autoUsedPassword?.let { pwd ->
                    ArchivePasswordStore.touch(req.context, pwd)
                    CabinetManager.notifyResult(OperationResult.AutoPasswordUsed(req.displayName, pwd.length))
                }
            }
            outcome
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            CabinetManager.notifyResult(OperationResult.PasswordRequired(e.fileName, emptyList()))
            SevenZipUtils.ExtractOutcome.FAILED
        }

    /**
     * 先试一次**无密码**：明文包（以及用错密码也能解开的 zip）绝不能进入密码本尝试，
     * 否则每个无密码包都会误报「使用了已保存的密码」。
     * 明文失败且报「需要密码」时，再逐个尝试密码本并隔离每次写盘产物。
     */
    private suspend fun extractWithRememberedPassword(
        req: Request,
        onAutoPassword: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ): SevenZipUtils.ExtractOutcome =
        extractWithRememberedPassword(
            req.context,
            req.file,
            req.displayName,
            req.format,
            req.explicitPassword,
            onAutoPassword,
            onEntry,
            req.reportStatus,
            req.reportProgress,
        )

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
    ): SevenZipUtils.ExtractOutcome {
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
            val outcome = extractWith(explicitPassword)
            if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
                ArchivePasswordStore.remember(context, String(explicitPassword))
            }
            return outcome
        }
        val plain =
            try {
                extractWith(null)
            } catch (_: SevenZipUtils.EncryptedArchiveException) {
                val candidates = ArchivePasswordStore.candidates(context)
                if (candidates.isEmpty()) throw SevenZipUtils.EncryptedArchiveException(displayName)
                return tryPasswordCandidates(context, displayName, candidates, null, onAutoPassword, extractWith)
            }
        // 明文尝试不是「需要密码」而是真损坏/格式不支持：不再试密码，直接把结果交回调用方
        return plain
    }

    /**
     * 逐个尝试候选密码，且每次失败都清掉本次写盘产物。
     * 7z 的 AES 不校验密码：错密码解出的乱码能「正常读完」并写盘，不清场会与正确内容混在一起。
     */
    internal suspend fun tryPasswordCandidates(
        context: Context,
        archiveName: String,
        candidates: List<String>,
        entities: MutableList<FileEntity>?,
        onAutoPassword: (String) -> Unit,
        extract: suspend (CharArray) -> SevenZipUtils.ExtractOutcome,
    ): SevenZipUtils.ExtractOutcome {
        candidates.forEachIndexed { index, candidate ->
            val chars = candidate.toCharArray()
            val attemptMark = entities?.size ?: 0
            try {
                val outcome = extract(chars)
                if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
                    onAutoPassword(candidate)
                    return outcome
                }
                return outcome
            } catch (_: SevenZipUtils.EncryptedArchiveException) {
                entities?.let { list ->
                    if (list.size > attemptMark) {
                        IngestionEngine.shredEntities(context, list.subList(attemptMark, list.size).toList())
                        while (list.size > attemptMark) {
                            list.removeAt(list.size - 1)
                        }
                    }
                }
                if (index == candidates.lastIndex) {
                    throw SevenZipUtils.EncryptedArchiveException(archiveName)
                }
            } finally {
                Arrays.fill(chars, '0')
            }
        }
        return SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE
    }
}
