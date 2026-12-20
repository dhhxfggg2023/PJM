package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.content.pm.PackageManager
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext

/**
 * 「备份已安装应用」：把安装包复制进资源柜的「其他」分类。
 *
 * 直接流式复制 `ApplicationInfo.sourceDir`：Android 没有公开 API 交出已安装应用的 APK，
 * 能拿到的只有这个只读文件。该方式快且不依赖 root 或 Shizuku，但备份不含应用私有数据，
 * 因此界面文案统一写作「安装包」。
 *
 * 单个应用失败（已卸载、路径消失、空间不足）不得中断整批。
 * 成功、失败与原因由 [BackupOutcome] 汇总。
 */
object ApkExporter {
    private const val TAG = "ApkExporter"

    /** 256 KB：单次读写即覆盖多数 APK，又不会在低端机上长期占用堆 */
    private const val COPY_BUFFER_SIZE = 256 * 1024

    /** 进度回调节流间隔：按块回调会让进度条每秒重组数十次 */
    private const val PROGRESS_MIN_INTERVAL_MS = 120L

    /**
     * 单个应用的备份结果。
     *
     * @property entities 已落库的实体，一个应用一条
     * @property failure 失败原因；null 表示安装包已成功入库
     */
    data class AppBackupResult(
        val packageName: String,
        val label: String,
        val entities: List<FileEntity>,
        val failure: String? = null,
    ) {
        val isSuccess: Boolean get() = failure == null && entities.isNotEmpty()
    }

    /** 整批备份的结果汇总 */
    data class BackupOutcome(
        val results: List<AppBackupResult>,
    ) {
        val successCount: Int get() = results.count { it.isSuccess }

        val failureCount: Int get() = results.size - successCount

        /** 真正入库的 APK 文件数 */
        val apkCount: Int get() = results.sumOf { it.entities.size }

        /** 失败原因（去重后），给结果弹窗逐条展示 */
        val failureReasons: List<String> get() = results.mapNotNull { it.failure }.distinct()
    }

    /**
     * 逐个提取选中的应用。
     *
     * @param onProgress (第几个应用, 总数, 应用名, 当前应用已写字节, 当前应用总字节)；
     *   只上报当前应用的进度，跨应用累计由调用方完成，这里不推算总大小
     */
    suspend fun exportApps(
        context: Context,
        packageNames: List<String>,
        fileDao: FileDao,
        onProgress: (index: Int, total: Int, label: String, appLoadedBytes: Long, appTotalBytes: Long) -> Unit = { _, _, _, _, _ -> },
    ): BackupOutcome =
        withContext(CabinetManager.PjmDispatchers.IO) {
            val results = ArrayList<AppBackupResult>(packageNames.size)
            packageNames.forEachIndexed { index, packageName ->
                coroutineContext.ensureActive()
                results +=
                    exportOne(context, packageName, fileDao) { label, loaded, total ->
                        onProgress(index + 1, packageNames.size, label, loaded, total)
                    }
            }
            BackupOutcome(results)
        }

    private suspend fun exportOne(
        context: Context,
        packageName: String,
        fileDao: FileDao,
        onBytes: (label: String, loaded: Long, total: Long) -> Unit,
    ): AppBackupResult {
        val packageManager = context.packageManager
        val packageInfo =
            runCatching { packageManager.getPackageInfo(packageName, PackageManager.GET_META_DATA) }.getOrNull()
                ?: return AppBackupResult(packageName, packageName, emptyList(), context.getString(R.string.app_backup_error_not_installed))
        val appInfo =
            packageInfo.applicationInfo
                ?: return AppBackupResult(packageName, packageName, emptyList(), context.getString(R.string.app_backup_error_no_apk))
        val label =
            runCatching { packageManager.getApplicationLabel(appInfo).toString() }
                .getOrNull()
                // 应用名中的换行会被命名规则保留，先折成空格再交给 ApkNaming
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: packageName
        // 只备份 base APK：一个应用对应一份文件，可直接安装与分享。
        // 商店分发产生的拆分 APK 不做兼容。
        val sourcePath = appInfo.sourceDir?.trim().orEmpty()
        val source = File(sourcePath)
        if (sourcePath.isEmpty() || !source.isFile) {
            return AppBackupResult(packageName, label, emptyList(), context.getString(R.string.app_backup_error_no_apk))
        }

        val fileName = ApkNaming.buildApkFileName(label, packageInfo.versionName)
        val importedAt = System.currentTimeMillis()
        val totalBytes = source.length().coerceAtLeast(0L)
        var loadedBytes = 0L
        var lastEmit = 0L

        val target = CabinetManager.getNextCabinetPath(context, CabinetManager.CAT_OTHERS, fileName, importedAt)
        // 数据库写入是否已提交：Room 的挂起写操作可能在提交之后才抛出 CancellationException，
        // 此时文件已是合法入库产物，再 shred 会留下「有行、无文件」的幽灵条目
        var committed = false
        try {
            // 空间必须在写入前检查：写到一半才失败会留下不进库、还要回收的半截 APK，
            // 用户只会看到一个没有原因的失败
            CabinetManager.ensureDiskSpace(context, totalBytes)
            copyWithProgress(source, target) { delta ->
                loadedBytes += delta
                val now = System.currentTimeMillis()
                if (now - lastEmit >= PROGRESS_MIN_INTERVAL_MS) {
                    lastEmit = now
                    onBytes(label, loadedBytes, totalBytes)
                }
            }
            val entity = entityFor(context, target, fileName, importedAt)
            try {
                fileDao.upsertLocked(entity)
                committed = true
            } catch (cancel: CancellationException) {
                // Room 的挂起写可能在事务已经提交之后才抛 CancellationException；
                // 此时副本已是合法入库产物，若 committed 仍为 false，外层 catch 会把
                // 已入库的文件 shred 掉，留下「有行、无文件」的幽灵条目。
                // 回查索引确认行确实在库里，是「已提交」还是「未提交」的唯一可靠判据。
                if (runCatching { fileDao.findByRelativePath(entity.relativePath) }.getOrNull() != null) {
                    committed = true
                }
                throw cancel
            }
            onBytes(label, loadedBytes, totalBytes)
            return AppBackupResult(packageName = packageName, label = label, entities = listOf(entity))
        } catch (cancel: CancellationException) {
            // 取消时必须删除半截文件：否则它会以孤儿文件形态留在资源柜目录，既占空间，
            // 又会在下次全量同步时被当成正常文件索引。
            // 若 DB 已提交（取消信号晚于提交到达），文件是合法产物，不得删除。
            if (decideCancellationCleanup(committed, target.exists()) == BackupCleanupDecision.SHRED_TARGET) {
                runCatching { CabinetManager.shredFile(target) }
            }
            throw cancel
        } catch (e: Exception) {
            if (decideFailureCleanup(target.exists()) == BackupCleanupDecision.SHRED_TARGET) {
                runCatching { CabinetManager.shredFile(target) }
            }
            PjmLogger.e(TAG, "备份 $packageName 失败", e)
            return AppBackupResult(
                packageName = packageName,
                label = label,
                entities = emptyList(),
                failure = e.message ?: context.getString(R.string.app_backup_error_copy_failed, fileName),
            )
        }
    }

    /**
     * 流式复制并回调进度。
     *
     * 先写 `<目标名>.tmp_<时间戳>` 再 rename：进程在写入中被杀时，目录里留下的是带临时标记的文件，
     * [CabinetManager.isTransientFile] 能识别并清理，而不会留下看似完整、实际截断的 APK。
     */
    private suspend fun copyWithProgress(
        source: File,
        target: File,
        onDelta: (Long) -> Unit,
    ) {
        val tempFile = File(target.parentFile, target.name + CryptoUtils.TEMP_FILE_MARKER + System.currentTimeMillis())
        try {
            FileInputStream(source).use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        onDelta(read.toLong())
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            if (!tempFile.renameTo(target)) {
                // 同目录 rename 正常不会失败；失败时退化为再复制一次，避免丢弃已写入的数据
                FileInputStream(tempFile).use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output, COPY_BUFFER_SIZE) }
                }
                tempFile.delete()
            }
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            runCatching { if (target.exists()) target.delete() }
            throw t
        }
    }

    private fun entityFor(
        context: Context,
        target: File,
        displayName: String,
        importedAt: Long,
    ): FileEntity =
        FileEntity(
            relativePath = CabinetManager.getRelativePath(context, target),
            // name 存清洗后的真实文件名，列表、分享与导出都展示它；
            // 物理名上的 UUID 尾缀由 FileUtils.normalizedDisplayName 剥除
            name = displayName,
            size = target.length(),
            category = CabinetManager.CAT_OTHERS,
            // lastModified 只有一个含义：磁盘上这个文件的真实 mtime。
            // 写导入时间会让「重建索引」把这一列改写成真实 mtime，缓存键随之漂移。
            lastModified = target.lastModified(),
            isImage = false,
            extension = "apk",
            contentHash = null,
            importedAt = importedAt,
            // 与入库时间同源，缺失会让导出的 APK 掉进 1970 分组、在热力图里消失
            importedDay = FileEntity.importedDayOf(importedAt, importedAt),
        )
}
