package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 把资源柜里的 zip/7z/rar 压缩包手动解压并逐条目入库。
 *
 * 与导入路径一致：先试明文、再试已保存密码；密码缺失或解压失败时只报错、不把原包当普通文件复制一份。
 * 进度统一走 [CabinetManager.TASK_EXTRACT] 单条任务卡，避免与「正在存放」轮番覆盖。
 */
internal object ArchiveCabinetExtractor {
    private const val TAG = "ArchiveCabinetExtractor"

    suspend fun extractToCabinet(
        context: Context,
        entity: FileEntity,
        fileDao: FileDao,
        explicitPassword: String? = null,
    ) = withContext(CabinetManager.PjmDispatchers.IO) {
        CabinetManager.registerTaskJob(CabinetManager.TASK_EXTRACT, currentCoroutineContext()[kotlinx.coroutines.Job])
        val archive = CabinetManager.getFileFromEntity(context, entity)
        val format = ArchiveFormatSniffer.resolve(archive, entity.name)
        val label = context.getString(R.string.status_extracting, FileUtils.normalizedDisplayName(entity))
        CabinetManager.updateProgress(0.1f, label, taskId = CabinetManager.TASK_EXTRACT)
        var count = 0
        var failedEntries = 0
        var fatal: String? = null
        try {
            val outcome =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = archive,
                    displayName = entity.name,
                    format = format,
                    explicitPassword = explicitPassword?.toCharArray(),
                    onAutoPassword = { pwd ->
                        ArchivePasswordStore.touch(context, pwd)
                        CabinetManager.notifyResult(OperationResult.AutoPasswordUsed(entity.name, pwd.length))
                    },
                    onEntry = { name, input ->
                        ensureActive()
                        val safeName = sanitizeEntryName(name)
                        CabinetManager
                            .digestFileToEntity(context, safeName, input)
                            .onFailure { failure ->
                                failedEntries++
                                PjmLogger.e(TAG, "压缩包条目入库失败: $name -> ${failure.message}")
                            }.onSuccess { stored ->
                                try {
                                    fileDao.upsertLocked(stored)
                                    count++
                                    CabinetManager.updateProgress(
                                        (0.1f + 0.8f * (count / 100f).coerceAtMost(1f)),
                                        label,
                                        taskId = CabinetManager.TASK_EXTRACT,
                                    )
                                } catch (e: Exception) {
                                    runCatching { CabinetManager.shredFile(CabinetManager.getFileFromEntity(context, stored)) }
                                    failedEntries++
                                    PjmLogger.e(TAG, "压缩包条目写库失败，已清理副本: $name", e)
                                }
                            }
                    },
                    reportStatus = { message ->
                        CabinetManager.updateProgress(0.5f, message, taskId = CabinetManager.TASK_EXTRACT)
                    },
                )
            if (outcome != SevenZipUtils.ExtractOutcome.EXTRACTED) fatal = context.getString(R.string.error_extract_failed, entity.name)
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            CabinetManager.notifyResult(OperationResult.PasswordRequired(entity.name, emptyList()))
            fatal = context.getString(R.string.error_extract_failed, entity.name)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            CabinetManager.clearProgress(CabinetManager.TASK_EXTRACT)
            throw cancel
        } catch (e: Exception) {
            PjmLogger.e(TAG, "解压入库失败: ${entity.name}", e)
            fatal = context.getString(R.string.error_extract_failed, entity.name)
        }
        when {
            fatal != null || count == 0 ->
                CabinetManager.updateProgress(0f, fatal ?: context.getString(R.string.error_extract_failed, entity.name), taskId = CabinetManager.TASK_EXTRACT, isError = true)
            failedEntries > 0 ->
                CabinetManager.updateProgress(1f, context.getString(R.string.status_extract_partial, count, failedEntries), taskId = CabinetManager.TASK_EXTRACT, isError = true)
            else ->
                CabinetManager.updateProgress(1f, context.getString(R.string.status_extract_complete, count), taskId = CabinetManager.TASK_EXTRACT)
        }
        delay(1500)
        CabinetManager.clearProgress(CabinetManager.TASK_EXTRACT)
        CabinetManager.triggerRefresh()
    }

    /** 防止 zip-slip：去掉绝对路径、盘符与 ..，只保留安全的文件名与相对目录 */
    private fun sanitizeEntryName(raw: String): String {
        val normalized = raw.replace('\\', '/').trimStart('/')
        val withoutDrive = normalized.substringAfterLast(':').trimStart('/')
        val parts = withoutDrive.split('/').filter { it.isNotBlank() && it != "." && it != ".." }
        return parts.joinToString("/").ifEmpty { "unnamed" }
    }
}
