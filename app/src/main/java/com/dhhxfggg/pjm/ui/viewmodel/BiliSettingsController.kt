package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.shizuku.EmbeddedPrivilegedIo
import com.dhhxfggg.pjm.domain.shizuku.ShizukuBridge
import com.dhhxfggg.pjm.domain.util.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

/**
 * Bilibili 缓存收割的控制器（扫描 / 合并 / 导入 / 源文件清理）。
 *
 * 从 SettingsViewModel 中拆出，负责全部 Bili 相关状态与操作；
 * ViewModel 持有本控制器并做门面转发，UI 调用契约不变。
 *
 * @param app Application（用于 getString 与 contentResolver）
 * @param repository 文件数据仓储
 * @param scope 协程作用域（通常传 viewModelScope）
 * @param settingsProvider 读取当前设置的 lambda（规避控制器对 uiState 的循环依赖）
 */
class BiliSettingsController(
    private val app: Application,
    private val repository: FileRepository,
    private val scope: CoroutineScope,
    private val settingsProvider: () -> Settings.AppSettings,
) {
    private val _biliItems = MutableStateFlow<List<BiliBridge.BiliCacheItem>?>(null)
    val biliItems: StateFlow<List<BiliBridge.BiliCacheItem>?> = _biliItems.asStateFlow()

    private val _isScanningBili = MutableStateFlow(false)
    val isScanningBili: StateFlow<Boolean> = _isScanningBili.asStateFlow()

    private val _biliMergedVideos = MutableStateFlow<List<BiliBridge.MergedVideoItem>?>(null)
    val biliMergedVideos: StateFlow<List<BiliBridge.MergedVideoItem>?> = _biliMergedVideos.asStateFlow()

    private val _isScanningBiliMerged = MutableStateFlow(false)
    val isScanningBiliMerged: StateFlow<Boolean> = _isScanningBiliMerged.asStateFlow()

    fun scanBiliCache(rootUri: Uri) {
        scope.launch {
            // 同一任务防连点，不同任务可并行
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_BILI_SCAN)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                return@launch
            }
            try {
                _isScanningBili.value = true
                val statusSearching = app.getString(R.string.status_searching_bili_cache)
                // 扫描遍历时长不确定，用无限循环进度条（isIndeterminate），
                CabinetManager.updateProgress(0f, statusSearching, taskId = CabinetManager.TASK_BILI_SCAN, isActive = true, isIndeterminate = true)

                val items =
                    try {
                        BiliBridge.scan(app, rootUri) { status ->
                            CabinetManager.updateProgress(
                                0f,
                                status,
                                taskId = CabinetManager.TASK_BILI_SCAN,
                                isActive = true,
                                isIndeterminate = true,
                            )
                        }
                    } catch (e: Exception) {
                        PjmLogger.e("BiliController", "Bili scan failed", e)
                        emptyList()
                    }

                if (items.isEmpty()) {
                    AppNoticeBus.warning(title = app.getString(R.string.toast_bili_no_cache_found))
                }

                _biliItems.value = if (items.isNotEmpty()) items else null
                _isScanningBili.value = false
                CabinetManager.updateProgress(
                    1f,
                    if (items.isNotEmpty()) app.getString(R.string.status_all_tasks_complete) else statusSearching,
                    taskId = CabinetManager.TASK_BILI_SCAN,
                )
                // 保留原有完成态延迟（让 100% 在 UI 上可见），释放统一交给 finally
                delay(800)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 扫描 B站目录要遍历 Android/data（Shizuku 或特权 IPC），失败很常见，
                // 没有这层 catch 就会直接闪退，而不是提示「没找到缓存」。
                PjmLogger.e("BiliController", "扫描缓存失败: ${e.javaClass.simpleName}", e as? Exception)
            } finally {
                // 协程取消或异常时也必须释放占位，否则 TASK_BILI_SCAN 会永久卡死；
                // 扫描标志同样在 finally 复位：只在成功路径复位时，BiliBridge.scan 抛异常会让
                // 「正在扫描」一直显示，按钮再也点不动。
                _isScanningBili.value = false
                CabinetManager.clearProgress(CabinetManager.TASK_BILI_SCAN)
                CabinetManager.endOperation(CabinetManager.TASK_BILI_SCAN)
            }
        }
    }

    fun clearBiliState() {
        _biliItems.value = null
    }

    fun scanBiliMerged(rootUri: Uri) {
        scope.launch {
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_BILI_SCAN_MERGED)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                return@launch
            }
            try {
                _isScanningBiliMerged.value = true
                CabinetManager.updateProgress(
                    0f,
                    app.getString(R.string.status_searching_bili_merged),
                    taskId = CabinetManager.TASK_BILI_SCAN_MERGED,
                )

                val items =
                    try {
                        BiliBridge.scanMergedVideos(app, rootUri) { status ->
                            CabinetManager.updateProgress(0f, status, taskId = CabinetManager.TASK_BILI_SCAN_MERGED)
                        }
                    } catch (e: Exception) {
                        PjmLogger.e("BiliController", "Bili merged scan failed", e)
                        emptyList()
                    }

                if (items.isEmpty()) {
                    AppNoticeBus.warning(title = app.getString(R.string.toast_bili_merged_empty))
                }

                _biliMergedVideos.value = if (items.isNotEmpty()) items else null
                _isScanningBiliMerged.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 与 scanBiliCache 对称：updateProgress 或状态赋值一旦抛异常，
                // 没有 catch 时会直接冒泡出 viewModelScope 造成闪退（#163）。
                PjmLogger.e("BiliController", "Bili merged scan failed: " + e.javaClass.simpleName, e as? Exception)
                AppNoticeBus.warning(title = app.getString(R.string.toast_bili_merged_empty))
            } finally {
                // finally 里同时清进度条目与扫描标志：只 endOperation 时，取消或异常会留下
                // 残余进度条目；扫描标志若只在成功路径复位，异常后按钮会永久禁用。
                _isScanningBiliMerged.value = false
                CabinetManager.clearProgress(CabinetManager.TASK_BILI_SCAN_MERGED)
                CabinetManager.endOperation(CabinetManager.TASK_BILI_SCAN_MERGED)
            }
        }
    }

    fun clearBiliMergedState() {
        _biliMergedVideos.value = null
    }

    fun importBiliMergedVideos(items: List<BiliBridge.MergedVideoItem>) {
        _biliMergedVideos.value = null
        scope.launch {
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_BILI_IMPORT_MERGED)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                _biliMergedVideos.value = items
                return@launch
            }
            try {
                val chain = ChainReporter(CabinetManager.TASK_BILI_IMPORT_MERGED, ProgressChains.BILI_IMPORT)
                withContext(CabinetManager.PjmDispatchers.IO) {
                    val total = items.size
                    val mergedAutoDelete = settingsProvider().biliMergedAutoDelete

                    // 按父文件夹分组，便于整目录合并与清理
                    val folderKey: (BiliBridge.MergedVideoItem) -> String = { item ->
                        item.shizukuPath?.substringBeforeLast('/')
                            ?: item.parentFolder?.let { if (it.scheme == "file") it.path ?: "" else it.toString() }
                            ?: ""
                    }
                    val itemsByFolder = items.groupBy(folderKey)
                    val importedOk = mutableSetOf<BiliBridge.MergedVideoItem>()

                    items.forEachIndexed { index, item ->
                        // 进入第 index 条只推进到 index/total，本条真正处理完才推进到 (index+1)/total
                        chain.report(0, index.toFloat() / total, app.getString(R.string.status_processing_bili_batch, index + 1, total, item.name))

                        val input =
                            try {
                                app.contentResolver.openInputStream(item.uri)
                            } catch (e: Exception) {
                                null
                            }
                        if (input != null) {
                            CabinetManager
                                .digestFileToEntity(
                                    context = app,
                                    fileName = item.name,
                                    inputStream = input,
                                    expectedSize = FileUtils.getFileSize(app, item.uri),
                                    overrideCategory = CabinetManager.CAT_BILI_VIDEOS,
                                ).onSuccess { entity ->
                                    repository.upsertLocked(entity)
                                    ThumbnailCache.generateVideoThumbnail(app, entity)
                                    importedOk.add(item)
                                }
                        }
                        chain.report(0, (index + 1).toFloat() / total, app.getString(R.string.status_processing_bili_batch, index + 1, total, item.name))
                    }

                    if (mergedAutoDelete) {
                        itemsByFolder.forEach { (key, folderItems) ->
                            if (key.isNotEmpty() && folderItems.all { it in importedOk }) {
                                deleteMergedSourceFolder(app, folderItems.first(), folderItems, importedOk)
                            } else {
                                folderItems.filter { it in importedOk }.forEach { deleteMergedSourceFile(app, it) }
                            }
                        }
                    }
                }
                // cleanupEmptyBiliDirs 虽是 suspend，内部并没有切线程：它会做 Shizuku IPC 并递归
                // 遍历 Android/data/<pkg>/download。写在 withContext(IO) 之外就会跑在主线程，
                // 批量导入完成后卡 UI 甚至 ANR。
                chain.report(1, 0f, app.getString(R.string.status_clearing_cache))
                withContext(CabinetManager.PjmDispatchers.IO) { BiliBridge.cleanupEmptyBiliDirs(app) }
                chain.report(1, 1f, app.getString(R.string.status_clearing_cache))
                chain.complete(app.getString(R.string.status_all_tasks_complete))
                delay(1000.milliseconds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                PjmLogger.e("BiliController", "导入合并视频失败: ${e.javaClass.simpleName}", e as? Exception)
            } finally {
                CabinetManager.clearProgress(CabinetManager.TASK_BILI_IMPORT_MERGED)
                CabinetManager.endOperation(CabinetManager.TASK_BILI_IMPORT_MERGED)
            }
            CabinetManager.triggerRefresh()
        }
    }

    /**
     * 删除已合并视频所在的整个 B站源文件夹，并向上清理空的父目录。
     * 依次尝试特权模式（shell 身份递归删除）、file:// 路径，最后用 SAF 删除父目录文档。
     *
     * 整目录删除只在「确实位于 B 站下载目录内」时允许；目录里混入其它文件时退化为
     * 只删已导入的单个视频，避免误删用户放在相邻目录里的资料。
     */
    private suspend fun deleteMergedSourceFolder(
        context: Context,
        item: BiliBridge.MergedVideoItem,
        folderItems: List<BiliBridge.MergedVideoItem> = listOf(item),
        importedOk: Set<BiliBridge.MergedVideoItem> = emptySet(),
    ) {
        try {
            if (!BiliBridge.canDeleteMergedFolder(context, folderItems, importedOk.map { it.name }.toSet())) {
                folderItems.filter { it in importedOk }.forEach { deleteMergedSourceFile(context, it) }
                return
            }
            if (item.shizukuPath != null) {
                val folder = item.shizukuPath.substringBeforeLast('/')
                var deleted = ShizukuBridge.deletePath(context, folder)
                if (!deleted) {
                    PjmLogger.w("BiliController", "Merged folder delete retry: $folder")
                    deleted = ShizukuBridge.deletePath(context, folder)
                }
                if (deleted) {
                    PjmLogger.i("BiliController", "Shizuku cleaned merged source folder: $folder")
                    cleanupEmptyBiliParents(context, folder)
                    return
                }
                PjmLogger.e("BiliController", "Shizuku merged folder delete failed: $folder")
            }
            val folderPath =
                item.parentFolder?.takeIf { it.scheme == "file" }?.path
                    ?: item.uri.path?.substringBeforeLast('/')
            if (folderPath != null) {
                val dir = File(folderPath)
                if (dir.exists() && dir.deleteRecursively()) {
                    PjmLogger.i("BiliController", "File cleaned merged source folder: $folderPath")
                    cleanupEmptyBiliParents(context, folderPath)
                    return
                }
            }
            if (item.parentFolder != null) {
                val ok =
                    try {
                        DocumentsContract.deleteDocument(context.contentResolver, item.parentFolder)
                        true
                    } catch (_: Exception) {
                        false
                    }
                if (ok) {
                    PjmLogger.i("BiliController", "SAF cleaned merged source folder: ${item.parentFolder}")
                    return
                }
            }
            deleteMergedSourceFile(context, item)
        } catch (e: Exception) {
            PjmLogger.e("BiliController", "Failed to clean merged source folder", e)
            folderItems.filter { it in importedOk }.forEach { deleteMergedSourceFile(context, it) }
        }
    }

    /**
     * 只删除单个已合并视频文件、不删文件夹。
     * 用于部分导入成功时的保守回退。
     */
    private suspend fun deleteMergedSourceFile(
        context: Context,
        item: BiliBridge.MergedVideoItem,
    ) {
        try {
            if (item.shizukuPath != null) {
                var deleted = ShizukuBridge.deletePath(context, item.shizukuPath)
                if (!deleted) {
                    PjmLogger.w("BiliController", "Merged delete retry: ${item.name}")
                    deleted = ShizukuBridge.deletePath(context, item.shizukuPath)
                }
                if (deleted) {
                    PjmLogger.i("BiliController", "Shizuku cleaned merged source: ${item.name}")
                    return
                }
            }
            if (item.uri.scheme == "file") {
                File(item.uri.path ?: "").delete()
                PjmLogger.i("BiliController", "File cleaned merged source: ${item.name}")
                return
            }
            val deleted =
                item.parentFolder?.let { parent ->
                    DocumentFile.fromTreeUri(context, parent)?.findFile(item.name)?.delete() ?: false
                } ?: false
            if (!deleted) DocumentFile.fromSingleUri(context, item.uri)?.delete()
            PjmLogger.i("BiliController", "Successfully cleaned merged video source: ${item.name}")
        } catch (e: Exception) {
            PjmLogger.e("BiliController", "Failed to clean merged video source", e)
        }
    }

    fun importBiliItems(items: List<BiliBridge.BiliCacheItem>) {
        _biliItems.value = null
        scope.launch {
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_BILI_IMPORT)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                _biliItems.value = items
                return@launch
            }
            try {
                val chain = ChainReporter(CabinetManager.TASK_BILI_IMPORT, ProgressChains.BILI_IMPORT)
                withContext(CabinetManager.PjmDispatchers.IO) {
                    val total = items.size
                    val biliAutoDelete = settingsProvider().biliAutoDelete

                    items.forEachIndexed { index, item ->
                        chain.report(0, index.toFloat() / total, app.getString(R.string.status_processing_bili_batch, index + 1, total, item.title))

                        val tempMp4 = File(app.cacheDir, "bili_merge_${System.nanoTime()}.mp4")

                        // 临时文件必须在**所有**退出路径上被删（#164）：
                        // 原先只在 merge 的 onSuccess/onFailure 里删，
                        // digestFileToEntity 抛异常或协程被取消时文件留在 cacheDir，
                        // 批量导入失败会持续堆积（几个 GB 的合并视频）。
                        try {
                            BiliBridge
                                .merge(app, item, tempMp4)
                                .onSuccess {
                                    if (tempMp4.exists() && tempMp4.length() > 0) {
                                        CabinetManager
                                            .digestFileToEntity(
                                                context = app,
                                                fileName = "${item.title}.mp4",
                                                inputStream = tempMp4.inputStream(),
                                                expectedSize = tempMp4.length(),
                                                overrideCategory = CabinetManager.CAT_BILI_VIDEOS,
                                            ).onSuccess { entity ->
                                                repository.upsertLocked(entity)
                                                ThumbnailCache.generateVideoThumbnail(app, entity)

                                                if (biliAutoDelete) {
                                                    try {
                                                        // 只删除本条目对应的两个 m4s 源文件，绝不递归删除父目录 ——
                                                        // 缓存目录里可能还放着用户没勾选的其他条目。
                                                        // 目录清理交给 cleanupEmptyBiliDirs（只删整棵树已无音视频的目录）。
                                                        val shizukuSources = listOfNotNull(item.shizukuVideoPath, item.shizukuAudioPath)
                                                        if (shizukuSources.isNotEmpty()) {
                                                            shizukuSources.forEach { p ->
                                                                runCatching { ShizukuBridge.deletePath(app, p) }
                                                                    .onFailure { PjmLogger.w("BiliController", "Delete failed: " + p) }
                                                            }
                                                            item.shizukuParentPath?.let { cleanupEmptyBiliParents(app, it) }
                                                        } else if (item.parentFolder.scheme == "file") {
                                                            listOf(item.videoM4s, item.audioM4s).forEach { u ->
                                                                runCatching { u.path?.let { File(it).delete() } }
                                                            }
                                                            val folderPath = item.parentFolder.path ?: ""
                                                            cleanupEmptyBiliParents(app, folderPath)
                                                        } else {
                                                            listOf(item.videoM4s, item.audioM4s).forEach { u ->
                                                                runCatching {
                                                                    if (DocumentsContract.isDocumentUri(app, u)) {
                                                                        DocumentsContract.deleteDocument(app.contentResolver, u)
                                                                    } else {
                                                                        app.contentResolver.delete(u, null, null)
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } catch (e: Exception) {
                                                        PjmLogger.e("BiliController", "Failed to clean Bili source files", e)
                                                    }
                                                }
                                            }
                                    }
                                    tempMp4.delete()
                                }.onFailure { fail ->
                                    PjmLogger.e("BiliController", "Merge fail: ${fail.message}")
                                    tempMp4.delete()
                                }
                        } finally {
                            // 兜底清理：异常与取消路径也会走到这里
                            runCatching { tempMp4.delete() }
                        }
                        chain.report(0, (index + 1).toFloat() / total, app.getString(R.string.status_processing_bili_batch, index + 1, total, item.title))
                    }
                }
                // 同 TASK_BILI_IMPORT_MERGED：这行会做 Shizuku IPC 与递归遍历，必须放在 IO 上。
                chain.report(1, 0f, app.getString(R.string.status_clearing_cache))
                withContext(CabinetManager.PjmDispatchers.IO) { BiliBridge.cleanupEmptyBiliDirs(app) }
                chain.report(1, 1f, app.getString(R.string.status_clearing_cache))
                chain.complete(app.getString(R.string.status_all_tasks_complete))
                delay(1000.milliseconds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                PjmLogger.e("BiliController", "导入缓存视频失败: ${e.javaClass.simpleName}", e as? Exception)
            } finally {
                CabinetManager.clearProgress(CabinetManager.TASK_BILI_IMPORT)
                CabinetManager.endOperation(CabinetManager.TASK_BILI_IMPORT)
            }
            CabinetManager.triggerRefresh()
        }
    }

    /**
     * 删除 B站视频文件夹后，向上清理空的父目录（download），最多上溯到 Android/data/<pkg>。
     * 只走内置特权服务或 File API；所有异常都被捕获，读取失败一律当作「非空」（安全优先）。
     */
    private suspend fun cleanupEmptyBiliParents(
        context: Context,
        deletedVideoDir: String,
    ) {
        try {
            val pkgRoot = deletedVideoDir.substringBefore("/download", missingDelimiterValue = deletedVideoDir)
            var dir = deletedVideoDir.substringBeforeLast('/')
            delay(300)
            repeat(3) {
                if (!dir.startsWith(pkgRoot) || dir.length <= pkgRoot.length) return
                val isEmpty =
                    try {
                        if (EmbeddedPrivilegedIo.isAvailable(context)) {
                            var r = EmbeddedPrivilegedIo.listFiles(context, dir)
                            if (r == null) {
                                delay(500)
                                r = EmbeddedPrivilegedIo.listFiles(context, dir)
                            }
                            r?.isEmpty() == true
                        } else {
                            File(dir).listFiles()?.isEmpty() == true
                        }
                    } catch (_: Exception) {
                        false
                    }
                if (!isEmpty) return
                val ok =
                    try {
                        if (EmbeddedPrivilegedIo.isAvailable(context)) {
                            EmbeddedPrivilegedIo.deletePath(context, dir)
                        } else {
                            File(dir).delete()
                        }
                    } catch (_: Exception) {
                        false
                    }
                if (ok) {
                    PjmLogger.i("BiliController", "Cleaned empty Bili parent dir: $dir")
                } else {
                    return
                }
                dir = dir.substringBeforeLast('/')
            }
        } catch (e: Exception) {
            PjmLogger.e("BiliController", "cleanupEmptyBiliParents failed", e)
        }
    }
}
