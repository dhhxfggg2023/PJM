package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * 把**资源柜里已有的压缩包**解压并入库（与外部分享导入不同：输入源本身已在库内）。
 *
 * 安全与一致性契约：
 * 1. **先攒后提交**：条目先 `digestFileToEntity` 落盘收集到局部 `staged`，不立即 `upsertLocked`；
 *    整包 `EXTRACTED` 后才统一提交 DB。失败或取消时 shred 全部 `staged` 副本，绝不留下乱码/半成品。
 * 2. **密码错就地反馈**：缺密码或密码错误时不发全局 `OperationResult.PasswordRequired`（避免误触发导入重试队列），
 *    而是返回 [Outcome.NeedPassword] / [Outcome.WrongPassword]，由调用方 UI 重新弹出密码框就地重试。
 * 3. **进度单调**：`reportStatus` 只更新文案、不改写进度值；进度本身单调递增，不被拉回 0.5f。
 */
internal object ArchiveCabinetExtractor {
    /** 解压互斥锁：防止用户同时点多个压缩包互相覆盖进度卡与并发写盘 */
    private val taskMutex = Mutex()

    sealed interface Outcome {
        data class Success(
            val extractedCount: Int,
        ) : Outcome

        /** 加密包但本次未给密码：界面应弹出密码框让用户输入 */
        data object NeedPassword : Outcome

        /** 用户已显式给密码但仍失败：密码错误（或包内加密条目损坏） */
        data object WrongPassword : Outcome

        data class Failed(
            val message: String,
        ) : Outcome
    }

    suspend fun extractToCabinet(
        context: Context,
        entity: FileEntity,
        fileDao: FileDao,
        explicitPassword: String?,
        passwordBook: ArchivePasswordBook = AndroidArchivePasswordBook(context),
    ): Outcome =
        taskMutex.withLock {
            val appContext = context.applicationContext
            val taskId = CabinetTasks.TASK_EXTRACT
            CabinetManager.updateProgress(0.05f, appContext.getString(R.string.status_extracting, entity.name), taskId = taskId)
            val staged = mutableListOf<FileEntity>()
            val stagedFailed = AtomicInteger(0)
            val chars = explicitPassword?.takeIf { it.isNotEmpty() }?.toCharArray()
            var result: Outcome = Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name))
            var committed = false
            try {
                val archive = CabinetManager.getFileFromEntity(appContext, entity)
                if (!archive.isFile) {
                    result = Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name))
                    return@withLock finish(appContext, entity, result, staged, fileDao, committed = false)
                }
                val format = ArchiveFormatSniffer.sniffOrNull(archive) ?: SevenZipUtils.formatOf(entity.name)
                var lastProgress = 0.05f
                var entryCount = 0

                val extractBlock: suspend (String, java.io.InputStream) -> Unit = { entryName, input ->
                    currentCoroutineContext().ensureActive()
                    if (CabinetTasks.isTaskCancelled(taskId)) throw CancellationException("extract cancelled")
                    val safeName = safeEntryFileName(entryName)
                    if (safeName != null) {
                        val outcome = CabinetManager.digestFileToEntity(appContext, safeName, input, expectedSize = 0L)
                        outcome
                            .onSuccess { stored -> staged.add(stored) }
                            .onFailure {
                                stagedFailed.incrementAndGet()
                                PjmLogger.w("ArchiveCabinetExtractor", "条目入库失败: $safeName")
                            }
                    }
                    entryCount++
                    // 进度单调递增：按当前已解出条目数平滑推进，上限 0.95f，不被 status 回调重置
                    lastProgress = maxOf(lastProgress, (0.05f + 0.9f * (entryCount / 32f)).coerceAtMost(0.95f))
                    CabinetManager.updateProgress(
                        lastProgress,
                        appContext.getString(R.string.status_extracting, safeName ?: entryName),
                        taskId = taskId,
                    )
                }

                try {
                    val outcome =
                        ArchiveIngestionRunner.extractWithRememberedPassword(
                            context = appContext,
                            file = archive,
                            displayName = entity.name,
                            format = format,
                            explicitPassword = chars,
                            // 库内浏览解压命中已保存密码：只提升其优先级，不发全局 AutoPasswordUsed 弹窗打扰当前页面
                            onAutoPassword = { pwd -> passwordBook.touch(pwd) },
                            onEntry = extractBlock,
                            reportStatus = { message ->
                                CabinetTasks.activeTasks.value.firstOrNull { it.taskId == taskId }?.let { task ->
                                    CabinetManager.updateProgress(task.progress, message, taskId = taskId)
                                }
                            },
                            entities = staged,
                            failedCounter = stagedFailed,
                            passwordBook = passwordBook,
                        )
                    result =
                        when {
                            outcome == SevenZipUtils.ExtractOutcome.EXTRACTED && staged.isNotEmpty() ->
                                Outcome.Success(staged.size)
                            outcome == SevenZipUtils.ExtractOutcome.EXTRACTED -> {
                                // 空包或条目全部不合法：空包是正常空结果，按 0 条成功返回并如实提示
                                if (stagedFailed.get() == 0) {
                                    Outcome.Success(0)
                                } else {
                                    Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name))
                                }
                            }
                            else -> Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name))
                        }
                } catch (e: SevenZipUtils.EncryptedArchiveException) {
                    result = if (chars != null) Outcome.WrongPassword else Outcome.NeedPassword
                }

                if (result is Outcome.Success) {
                    if (staged.isNotEmpty()) {
                        withContext(NonCancellable) {
                            CabinetManager.withPublishLock { fileDao.upsertAll(staged.toList()) }
                        }
                    }
                    committed = true
                    CabinetManager.triggerRefresh()
                }
                return@withLock finish(appContext, entity, result, staged, fileDao, committed)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    if (!committed) rollbackUncommitted(appContext, staged)
                    CabinetManager.clearProgress(taskId)
                }
                throw e
            } catch (e: Throwable) {
                PjmLogger.e("ArchiveCabinetExtractor", "解压失败: ${entity.name}", e as? Exception)
                if (committed) return@withLock Outcome.Success(staged.size)
                val err = Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name))
                finish(appContext, entity, err, staged, fileDao, committed = false)
            } finally {
                chars?.let { java.util.Arrays.fill(it, '0') }
            }
        }

    /**
     * 把压缩包内**单个指定条目**解压并入库（供「不可预览」条目页的「解压此文件到资源柜」按钮调用）。
     *
     * 同样遵循先落到临时目录/暂存区、成功后才写库、失败或取消完整回滚。
     */
    suspend fun extractSingleEntryToCabinet(
        context: Context,
        entity: FileEntity,
        entryPath: String,
        fileDao: FileDao,
        entryOrdinal: Int = -1,
        explicitPassword: String?,
        savedPasswords: List<String>,
        passwordBook: ArchivePasswordBook = AndroidArchivePasswordBook(context),
    ): Outcome =
        taskMutex.withLock {
            val appContext = context.applicationContext
            val taskId = CabinetTasks.TASK_EXTRACT
            val archive = CabinetManager.getFileFromEntity(appContext, entity)
            if (!archive.isFile) {
                return@withLock finish(appContext, entity, Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name)), mutableListOf(), fileDao, committed = false)
            }
            CabinetManager.updateProgress(
                0.05f,
                appContext.getString(R.string.status_extracting, safeEntryFileName(entryPath) ?: entryPath),
                taskId = taskId,
            )
            val tempDir = File(appContext.filesDir, "archive_entry_" + System.nanoTime()).apply { mkdirs() }
            val out = File(tempDir, "entry.bin")
            var committedEntity: FileEntity? = null
            var committedToDb = false
            try {
                val result =
                    withContext(Dispatchers.IO) {
                        ArchiveBrowser.extractEntryWithSavedPassword(
                            archive = archive,
                            entryPath = entryPath,
                            target = out,
                            explicitPassword = explicitPassword,
                            savedPasswords = savedPasswords,
                            onPasswordHit = { hit -> passwordBook.remember(hit) },
                            entryOrdinal = entryOrdinal,
                        )
                    }
                // 阻塞式提取不感知协程取消：写库前必须检查取消，用户点了取消就不能把文件塞进库里
                currentCoroutineContext().ensureActive()
                if (CabinetTasks.isTaskCancelled(taskId)) throw CancellationException("extract cancelled")
                if (result == ArchiveBrowser.ExtractResult.NeedPassword) {
                    return@withLock finish(
                        appContext,
                        entity,
                        if (explicitPassword.isNullOrEmpty()) Outcome.NeedPassword else Outcome.WrongPassword,
                        mutableListOf(),
                        fileDao,
                        false,
                    )
                }
                if (result != ArchiveBrowser.ExtractResult.Ok || !out.exists()) {
                    return@withLock finish(
                        appContext,
                        entity,
                        Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name)),
                        mutableListOf(),
                        fileDao,
                        false,
                    )
                }
                val displayName =
                    safeEntryFileName(entryPath) ?: "entry"
                val digested = CabinetManager.digestFileToEntity(appContext, displayName, out.inputStream(), expectedSize = out.length())
                val stored = digested.getOrNull()
                if (stored == null) {
                    return@withLock finish(
                        appContext,
                        entity,
                        Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name)),
                        mutableListOf(),
                        fileDao,
                        false,
                    )
                }
                withContext(NonCancellable) {
                    CabinetManager.withPublishLock { fileDao.upsertLocked(stored) }
                }
                committedEntity = stored
                committedToDb = true
                CabinetManager.triggerRefresh()
                return@withLock finish(appContext, entity, Outcome.Success(1), mutableListOf(stored), fileDao, committed = true)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    // 已写库的行绝不能把磁盘文件删掉（否则留下幽灵索引）；未入库的临时产物一律清掉
                    if (!committedToDb) committedEntity?.let { CabinetManager.shredFile(CabinetManager.getFileFromEntity(appContext, it)) }
                    CabinetManager.clearProgress(taskId)
                }
                throw e
            } catch (e: Exception) {
                PjmLogger.e("ArchiveCabinetExtractor", "单条目解压入库失败: $entryPath", e)
                if (committedToDb) return@withLock Outcome.Success(1)
                return@withLock finish(
                    appContext,
                    entity,
                    Outcome.Failed(appContext.getString(R.string.error_extract_failed, entity.name)),
                    committedEntity?.let { mutableListOf(it) } ?: mutableListOf(),
                    fileDao,
                    committed = false,
                )
            } finally {
                withContext(NonCancellable) {
                    runCatching { tempDir.deleteRecursively() }
                }
            }
        }

    private suspend fun finish(
        context: Context,
        entity: FileEntity,
        result: Outcome,
        staged: MutableList<FileEntity>,
        fileDao: FileDao,
        committed: Boolean,
    ): Outcome =
        withContext(NonCancellable) {
            if (!committed) rollbackUncommitted(context, staged)
            when (result) {
                is Outcome.Success -> {
                    val msg =
                        if (result.extractedCount > 0) {
                            context.getString(R.string.status_archive_extracted_summary, result.extractedCount)
                        } else {
                            context.getString(R.string.status_archive_empty, entity.name)
                        }
                    CabinetManager.updateProgress(1f, msg, taskId = CabinetTasks.TASK_EXTRACT, isError = false)
                    AppNoticeBus.success(msg)
                }
                Outcome.NeedPassword -> {
                    // 缺密码：清掉进度条，把控制权交还 UI 弹密码框（不残留「失败」横幅误导用户）
                    CabinetManager.clearProgress(CabinetTasks.TASK_EXTRACT)
                }
                Outcome.WrongPassword -> {
                    CabinetManager.clearProgress(CabinetTasks.TASK_EXTRACT)
                    AppNoticeBus.warning(context.getString(R.string.error_extract_password_wrong, entity.name))
                }
                is Outcome.Failed -> {
                    // 失败横幅交给 CabinetTasks 自带的 2.5s 自动清理，不提前 1.5s 强清抹掉
                    CabinetManager.updateProgress(1f, result.message, taskId = CabinetTasks.TASK_EXTRACT, isError = true)
                    AppNoticeBus.warning(result.message)
                }
            }
            result
        }

    private fun rollbackUncommitted(
        context: Context,
        staged: MutableList<FileEntity>,
    ) {
        if (staged.isEmpty()) return
        // staged 里的实体尚未写入 DB（只有整包成功才统一 upsert），失败时直接物理 shred 副本即可，
        // 不动数据库，天然不会误删已有索引行。
        staged.forEach { e ->
            runCatching { CabinetManager.shredFile(CabinetManager.getFileFromEntity(context, e)) }
        }
        staged.clear()
    }

    /**
     * 包内路径净化为安全的**纯文件名**（资源柜是扁平按分类存放，不保留包内目录层级）：
     * 防 zip-slip、剥盘符与控制字符、处理 `..`/空段；`:` 替换为 `_` 而不是截断前半段。
     */
    internal fun safeEntryFileName(rawName: String): String? {
        val normalized = rawName.replace('\\', '/')
        val segment =
            normalized
                .split('/')
                .map { it.trim() }
                .lastOrNull { it.isNotEmpty() && it != "." && it != ".." }
                ?: return null
        val cleaned =
            segment
                .replace(':', '_')
                .replace(Regex("[\\u0000-\\u001f<>,\"|?*]"), "_")
                .trim()
                .let { truncateUtf8KeepExtension(it, 240) }
        return cleaned.takeIf { it.isNotBlank() && it != "." && it != ".." }
    }

    /** 按 UTF-8 **字节**数截断（Android 底层文件系统单文件名上限 255 字节），保留扩展名且不切断多字节字符 */
    internal fun truncateUtf8KeepExtension(
        name: String,
        maxBytes: Int,
    ): String {
        if (name.toByteArray(Charsets.UTF_8).size <= maxBytes) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0 && name.length - dot <= 16) name.substring(dot) else ""
        val base = if (ext.isNotEmpty()) name.substring(0, dot) else name
        val baseBudget = (maxBytes - ext.toByteArray(Charsets.UTF_8).size).coerceAtLeast(32)
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < base.length) {
            val cp = base.codePointAt(i)
            val ch = String(Character.toChars(cp))
            val bLen = ch.toByteArray(Charsets.UTF_8).size
            if (used + bLen > baseBudget) break
            sb.append(ch)
            used += bLen
            i += Character.charCount(cp)
        }
        return sb.toString().trimEnd('.', ' ') + ext
    }
}
