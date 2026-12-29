package com.dhhxfggg.pjm.domain.transfer

import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File

data class PushJobItem(
    val entity: FileEntity,
    val file: File,
    val day: String,
    val name: String,
    val uuid: String,
)

data class PushFailure(
    val item: PushJobItem,
    val reason: String,
)

data class PushBatchResult(
    val done: Int,
    val skipped: Int,
    val bytes: Long,
    val avgSpeed: Long,
    val failed: List<PushFailure>,
    val fatalError: String?,
    val cancelled: Boolean,
) {
    val failedCount: Int get() = failed.size
}

/**
 * 推送批次执行器（纯 Kotlin，不依赖 Android，独立 JVM 测试）：
 * - 用户取消立即停止，取消的文件不计入失败；
 * - 全局致命错误（认证失败、磁盘满/FAT32、分类或日期非法）立即熔断，不再把剩余几千个文件各失败一遍；
 * - 瞬时断连/超时先记为待补传，首轮结束后延迟集中补传（默认最多 2 轮），拔线重插后自动续上。
 *   补传期间 done 保持单调不倒退，失败数随着补传成功实时减少。
 */
object TransferPushRunner {
    suspend fun run(
        items: List<PushJobItem>,
        retryRounds: Int = 2,
        retryDelayMs: Long = 1500L,
        isCancelled: () -> Boolean,
        sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
        transferOne: suspend (PushJobItem, Int, Int, (Long) -> Unit) -> Boolean,
        onProgress: (done: Int, total: Int, bytes: Long, skipped: Int, failed: Int, speed: Long, avgSpeed: Long, error: String?) -> Unit,
    ): PushBatchResult {
        val total = items.size
        var done = 0
        var skipped = 0
        var bytes = 0L
        var speedWindowAt = System.currentTimeMillis()
        var speedWindowBytes = 0L
        var shownSpeed = 0L
        var avgStartedAt = 0L
        var avgSpeed = 0L

        val pending = LinkedHashMap<PushJobItem, String>()

        fun refreshSpeed() {
            val now = System.currentTimeMillis()
            if (now - speedWindowAt >= SPEED_WINDOW_MS) {
                val elapsed = (now - speedWindowAt).coerceAtLeast(1L)
                shownSpeed = ((bytes - speedWindowBytes) * 1000L / elapsed).coerceAtLeast(0L)
                speedWindowAt = now
                speedWindowBytes = bytes
            }
            if (avgStartedAt == 0L && bytes > 0L) avgStartedAt = now
            if (avgStartedAt > 0L) avgSpeed = (bytes * 1000L / (now - avgStartedAt).coerceAtLeast(1L)).coerceAtLeast(0L)
        }

        suspend fun transferWithProgress(
            item: PushJobItem,
            index: Int,
            count: Int,
        ): Boolean {
            val baseBefore = bytes
            var lastUiAt = 0L
            try {
                val skippedOnPc =
                    transferOne(item, index, count) { sent ->
                        bytes = baseBefore + sent
                        val now = System.currentTimeMillis()
                        if (now - lastUiAt >= UI_THROTTLE_MS) {
                            lastUiAt = now
                            refreshSpeed()
                            onProgress(done, total, bytes, skipped, pending.size, shownSpeed, avgSpeed, null)
                        }
                    }
                if (skippedOnPc) skipped++ else bytes = baseBefore + item.file.length()
                return skippedOnPc
            } catch (e: Exception) {
                bytes = baseBefore
                throw e
            }
        }

        for ((idx, item) in items.withIndex()) {
            if (isCancelled()) return PushBatchResult(done, skipped, bytes, avgSpeed, toFailures(pending), null, true)
            try {
                transferWithProgress(item, idx + 1, total)
            } catch (e: Exception) {
                val kind = (e as? TransferUploadException)?.kind ?: TransferErrorPolicy.classify(e.message)
                if (isCancelled() || kind == TransferErrorKind.CANCELLED) return PushBatchResult(done, skipped, bytes, avgSpeed, toFailures(pending), null, true)
                if (TransferErrorPolicy.isFatalBatchError(kind)) {
                    val msg = e.message ?: "传输中止"
                    done++
                    val failed = toFailures(pending) + PushFailure(item, msg)
                    onProgress(done, total, bytes, skipped, failed.size, shownSpeed, avgSpeed, msg)
                    return PushBatchResult(done, skipped, bytes, avgSpeed, failed, msg, false)
                }
                pending[item] = e.message.orEmpty()
            }
            done++
            refreshSpeed()
            onProgress(done, total, bytes, skipped, pending.size, shownSpeed, avgSpeed, pending.values.lastOrNull())
        }

        var round = 0
        while (pending.isNotEmpty() && round < retryRounds && !isCancelled()) {
            round++
            if (retryDelayMs > 0L) sleep(retryDelayMs * round)
            val snapshot = pending.keys.toList()
            for ((idx, item) in snapshot.withIndex()) {
                if (isCancelled()) return PushBatchResult(done, skipped, bytes, avgSpeed, toFailures(pending), null, true)
                try {
                    transferWithProgress(item, idx + 1, snapshot.size)
                    pending.remove(item)
                } catch (e: Exception) {
                    val kind = (e as? TransferUploadException)?.kind ?: TransferErrorPolicy.classify(e.message)
                    if (isCancelled() || kind == TransferErrorKind.CANCELLED) return PushBatchResult(done, skipped, bytes, avgSpeed, toFailures(pending), null, true)
                    if (TransferErrorPolicy.isFatalBatchError(kind)) {
                        pending.remove(item)
                        val msg = e.message ?: "传输中止"
                        pending.putIfAbsent(item, msg)
                        onProgress(done, total, bytes, skipped, pending.size, shownSpeed, avgSpeed, msg)
                        return PushBatchResult(done, skipped, bytes, avgSpeed, toFailures(pending), msg, false)
                    }
                    pending[item] = e.message.orEmpty()
                }
                refreshSpeed()
                onProgress(done, total, bytes, skipped, pending.size, shownSpeed, avgSpeed, pending.values.lastOrNull())
            }
        }
        val failed = toFailures(pending)
        return PushBatchResult(done, skipped, bytes, avgSpeed, failed, null, isCancelled())
    }

    private fun toFailures(map: Map<PushJobItem, String>): List<PushFailure> = map.entries.map { PushFailure(it.key, it.value) }

    private const val SPEED_WINDOW_MS = 1000L
    private const val UI_THROTTLE_MS = 150L
}
