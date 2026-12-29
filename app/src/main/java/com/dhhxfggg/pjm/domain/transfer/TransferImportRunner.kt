package com.dhhxfggg.pjm.domain.transfer

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

data class TransferImportBatchResult(
    val importedCount: Int,
    val failedCount: Int,
    val skippedExistingCount: Int,
    val done: Int,
    val totalFiles: Int,
    val bytesDownloaded: Long,
    val cancelled: Boolean,
    val fatalError: String?,
)

/**
 * 从电脑取回（电脑→手机）的纯逻辑执行器：
 * - 开始前预检手机剩余空间，不够整批直接拒开，一个文件都不下载；
 * - 下载每个文件前与写入过程中都守住「系统空间底线」，一旦跌破立即删掉当前半截分片并熔断整批（已落盘文件保留）；
 * - 每个分类只在批次开始时读取一次 (名字,大小) 去重集合，不再按文件夹重复查全表；
 * - 绝不为每个文件起一个算 MD5 协程，批量结束后统一触发一次 [onHashBackfill]（单飞慢速指纹队列）。
 */
object TransferImportRunner {
    suspend fun run(
        cabinetRoot: File,
        partsDir: File,
        identityStore: TransferIdentityStore,
        chosen: List<PcFolder>,
        isCancelled: () -> Boolean,
        listFiles: suspend (category: String, date: String) -> List<PcFile>,
        loadKnown: suspend (category: String) -> Set<Pair<String, Long>>,
        usableBytesExact: () -> Long,
        totalCapacity: () -> Long,
        reserveOverrideBytes: Long? = null,
        downloadToPart: suspend (category: String, date: String, name: String, target: File, expectedSize: Long, onBytes: (Long) -> Unit, isCancelled: () -> Boolean) -> Unit,
        renameAndInsert: suspend (part: File, finalFile: File, entity: FileEntity) -> Unit,
        onHashBackfill: () -> Unit,
        onProgress: (done: Int, total: Int, bytes: Long, skipped: Int, failed: Int, speed: Long, avgSpeed: Long) -> Unit,
    ): TransferImportBatchResult {
        val reserve = reserveOverrideBytes ?: TransferSpaceGuard.reserveBytes(totalCapacity())
        val plannedBytes = chosen.sumOf { it.size }
        val totalFiles = chosen.sumOf { it.count }
        val pre = TransferSpaceGuard.precheck(usableBytesExact(), reserve, plannedBytes)
        if (!pre.ok) {
            return TransferImportBatchResult(0, 0, 0, 0, totalFiles, 0L, false, pre.reason)
        }
        partsDir.mkdirs()
        var done = 0
        var imported = 0
        var failed = 0
        var skipped = 0
        var bytes = 0L
        var speedWindowAt = System.currentTimeMillis()
        var speedWindowBytes = 0L
        var shownSpeed = 0L
        var avgStartedAt = 0L
        var avgSpeed = 0L
        var fatalError: String? = null
        var cancelled = false
        val knownByCategory = HashMap<String, MutableSet<Pair<String, Long>>>()
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        dateFmt.isLenient = false

        fun refreshSpeed() {
            val now = System.currentTimeMillis()
            if (now - speedWindowAt >= 1000L) {
                val elapsed = (now - speedWindowAt).coerceAtLeast(1L)
                shownSpeed = ((bytes - speedWindowBytes) * 1000L / elapsed).coerceAtLeast(0L)
                speedWindowAt = now
                speedWindowBytes = bytes
            }
            if (avgStartedAt == 0L && bytes > 0L) avgStartedAt = now
            if (avgStartedAt > 0L) avgSpeed = (bytes * 1000L / (now - avgStartedAt).coerceAtLeast(1L)).coerceAtLeast(0L)
        }

        batchLoop@ for (folder in chosen) {
            if (isCancelled()) {
                cancelled = true
                break
            }
            val list = listFiles(folder.category, folder.date)
            if (list.isEmpty()) continue
            val known = knownByCategory[folder.category] ?: HashSet(loadKnown(folder.category)).also { knownByCategory[folder.category] = it }
            for (item in list) {
                if (isCancelled()) {
                    cancelled = true
                    break@batchLoop
                }
                if (!known.add(item.name to item.size)) {
                    done++
                    skipped++
                    onProgress(done, totalFiles, bytes, skipped, failed, shownSpeed, avgSpeed)
                    continue
                }
                if (!TransferSpaceGuard.canWriteNext(usableBytesExact(), reserve, item.size)) {
                    fatalError = TransferSpaceGuard.precheck(usableBytesExact(), reserve, item.size).reason
                        ?: "手机磁盘空间不足，已安全停止取回"
                    break@batchLoop
                }
                val part = TransferIdentityStore.partFileFor(partsDir, folder.category, folder.date, item.name, item.size)
                val baseBytes = bytes
                var attempt = 0
                var completed = false
                var itemError: Exception? = null
                while (true) {
                    if (isCancelled()) break
                    try {
                        var lastChecked = 0L
                        downloadToPart(
                            folder.category,
                            folder.date,
                            item.name,
                            part,
                            item.size,
                            { readSoFar ->
                                bytes = baseBytes + readSoFar
                                if (readSoFar - lastChecked >= TransferSpaceGuard.STREAM_CHECK_INTERVAL_BYTES) {
                                    lastChecked = readSoFar
                                    if (!TransferSpaceGuard.isStreamSpaceStillSafe(usableBytesExact(), reserve)) {
                                        throw TransferUploadException(TransferErrorKind.FATAL_DISK, TransferSpaceGuard.streamAbortMessage(reserve))
                                    }
                                }
                            },
                            isCancelled,
                        )
                        // 落盘改名前再确认一次：既兜住「本文件刚写完就把盘占满」，也兜住测试/外部占用导致的骤降
                        if (!TransferSpaceGuard.isStreamSpaceStillSafe(usableBytesExact(), reserve)) {
                            throw TransferUploadException(TransferErrorKind.FATAL_DISK, TransferSpaceGuard.streamAbortMessage(reserve))
                        }
                        completed = true
                        break
                    } catch (e: Exception) {
                        itemError = e
                        val kind = (e as? TransferUploadException)?.kind ?: TransferErrorPolicy.classify(e.message)
                        if (kind == TransferErrorKind.FATAL_DISK || TransferErrorPolicy.isFatalBatchError(kind) || isCancelled()) {
                            // 磁盘满导致中止时删掉半截分片，别把最后一点空间继续占着
                            if (kind == TransferErrorKind.FATAL_DISK) part.delete()
                            break
                        }
                        if (attempt >= 1) break
                        attempt++
                        kotlinx.coroutines.delay(800L)
                    }
                }
                if (!completed) {
                    val err = itemError ?: Exception("已取消")
                    val kind = (err as? TransferUploadException)?.kind ?: TransferErrorPolicy.classify(err.message)
                    done++
                    known.remove(item.name to item.size)
                    if (isCancelled() || kind == TransferErrorKind.CANCELLED) {
                        cancelled = isCancelled()
                        bytes = baseBytes
                        onProgress(done, totalFiles, bytes, skipped, failed, shownSpeed, avgSpeed)
                        if (cancelled) break@batchLoop else continue
                    }
                    bytes = baseBytes
                    if (TransferErrorPolicy.isFatalBatchError(kind)) {
                        fatalError = err.message ?: "取回失败：$kind"
                        if (kind == TransferErrorKind.FATAL_DISK) failed++ else failed = failed
                        onProgress(done, totalFiles, bytes, skipped, failed, shownSpeed, avgSpeed)
                        break@batchLoop
                    }
                    failed++
                    refreshSpeed()
                    onProgress(done, totalFiles, bytes, skipped, failed, shownSpeed, avgSpeed)
                    continue
                }

                // 发布完整分片到资源柜
                val dir = File(cabinetRoot, folder.category).apply { mkdirs() }
                val ext = FileUtils.getFileExtension(item.name)
                val uuid = UUID.randomUUID().toString()
                val finalFile = File(dir, if (ext.isEmpty()) uuid else uuid + "." + ext)
                try {
                    FileOutputStream(part, true).use { it.fd.sync() }
                    val stamp = folderDateMillis(dateFmt, folder.date) ?: System.currentTimeMillis()
                    part.setLastModified(stamp)
                    val entity =
                        FileEntity(
                            relativePath = folder.category + "/" + finalFile.name,
                            name = item.name,
                            size = part.length(),
                            category = folder.category,
                            lastModified = part.lastModified(),
                            isImage = FileUtils.isImageFile(item.name),
                            extension = ext,
                            contentHash = null,
                            importedAt = stamp,
                            importedDay = FileEntity.importedDayOf(stamp, stamp),
                        )
                    renameAndInsert(part, finalFile, entity)
                    runCatching { identityStore.rememberImported(entity.relativePath, item.originUuid, folder.category, item.name, entity.size, folder.date) }
                    imported++
                } catch (e: Exception) {
                    runCatching { if (finalFile.exists()) finalFile.delete() }
                    failed++
                    known.remove(item.name to item.size)
                    bytes = baseBytes
                    val msg = e.message ?: "落盘失败"
                    if (TransferErrorPolicy.classify(msg) == TransferErrorKind.FATAL_DISK || e is java.io.IOException) {
                        fatalError = "手机写入资源柜失败（可能是磁盘已满）：$msg"
                        onProgress(done, totalFiles, bytes, skipped, failed, shownSpeed, avgSpeed)
                        break@batchLoop
                    }
                }
                done++
                refreshSpeed()
                onProgress(done, totalFiles, bytes, skipped, failed, shownSpeed, avgSpeed)
            }
        }
        runCatching { identityStore.flush() }
        if (imported > 0) runCatching { onHashBackfill() }
        return TransferImportBatchResult(imported, failed, skipped, done, totalFiles, bytes, cancelled, fatalError)
    }

    private fun folderDateMillis(
        fmt: SimpleDateFormat,
        date: String,
    ): Long? = runCatching { fmt.parse(date)?.time }.getOrNull()
}
