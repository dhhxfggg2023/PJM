package com.dhhxfggg.pjm.domain.util

import java.io.File

/**
 * 「清理缓存与临时文件」的唯一所有者。
 *
 * ### 为什么统计与清理必须共用一份清单
 * 设置页以前显示整个 cacheDir 的递归大小，但真正删的只有 reader_pages、pjm_updates 和几个固定前缀；
 * 清完之后数字不归零，用户会以为没清干净。这里把「哪些东西属于可清理的临时缓存」收成一个 [targets]：
 * [clearableBytes] 只累加它，[clear] 也只删除它，显示的大小就是点下去会释放的大小。
 *
 * ### 哪些不在这里
 * - 持久化缩略图（filesDir/thumbnails）与 Coil 磁盘缓存（filesDir/pjm_thumbnail_cache）：派生代价高，跟随源文件；
 *   注意设置页清理入口只清 Coil 的**内存缓存**，不再调用 diskCache.clear()，否则与「保留缩略图」的文案矛盾；
 * - pjm_named_share：正在分享的规范名副本，外部应用还在读，回收只走它自己的 24 小时 TTL；
 * - ai_exports / log_exports / ai_download / encrypted_exports（.pjmbak 备份）里 24 小时内的新条目：接收方或下载任务可能正在读，不清；
 * - 未知目录/文件：不是本应用登记的临时产物，不猜、不删、也不计入可清理占用。
 */
object CacheCleanup {
    /** 整目录清理：全是可以按需重建的临时产物 */
    private val WHOLE_DIRS = listOf("reader_pages", "pjm_archive_preview")

    /**
     * 应用内更新的下载目录。
     *
     * 正在下载时不能整目录删：UpdateChecker 的断点续传正往 `pjm_update.apk` 与 `.download` 写，
     * 删掉后写入会落到已 unlink 的 inode，下载最终报空内容/失败，或续传断点丢失。
     * 只在没有下载进行时清（由调用方通过 [canClearUpdates] 传入），
     * 并且只清超过 [SHARED_TTL_MS] 的陈旧文件 —— 刚下载好的安装包可能正要交给系统安装器。
     */
    private const val UPDATE_DIR = "pjm_updates"

    /**
     * cacheDir 根下按前缀认领的临时文件/目录：
     * 合并音视频（bili_merge_ / bili_v_ / bili_a_）、解压索引（ext_idx_）、RAR 条目（rar_entry_）、
     * 摘要临时文件（digest_）、知识导入副本（knowledge_import_）。
     */
    private val TEMP_PREFIXES =
        listOf("bili_merge_", "bili_v_", "bili_a_", "ext_idx_", "rar_entry_", "digest_", "knowledge_import_")

    /**
     * 对外分享/导出的临时副本（ai_exports、log_exports）与 AI 下载工作目录（ai_download）：
     * 接收方或工具可能正在读，不能整目录清；只清理超过 [SHARED_TTL_MS] 的陈旧项。
     */
    private val SHARED_TTL_DIRS = listOf("ai_exports", "log_exports", "ai_download", "encrypted_exports")

    /** 分享/导出副本的保留时长；与 AiPackageIo 和规范名分享副本的 24 小时 TTL 保持一致 */
    internal const val SHARED_TTL_MS = 24L * 60 * 60 * 1000 // 24h

    /** 一次清理的结果：实际释放的字节数，以及删不掉的条目名（用于如实提示，而不是照弹「已清理」） */
    data class Result(
        val freedBytes: Long,
        val failedNames: List<String>,
    )

    /** 当前清理会释放的字节数；口径与 [clear] 完全相同 */
    fun clearableBytes(
        cacheDir: File,
        now: Long = System.currentTimeMillis(),
        updatesBusy: Boolean = false,
    ): Long = targets(cacheDir, now, updatesBusy).sumOf(::sizeOf)

    /** 清理可清条目；删不掉的保留现场并如实记入 [Result.failedNames] */
    fun clear(
        cacheDir: File,
        now: Long = System.currentTimeMillis(),
        updatesBusy: Boolean = false,
    ): Result = clear(cacheDir, now, updatesBusy) { it.deleteRecursively() }

    internal fun clear(
        cacheDir: File,
        now: Long,
        updatesBusy: Boolean = false,
        remove: (File) -> Boolean,
    ): Result {
        var freed = 0L
        val failed = mutableListOf<String>()
        for (target in targets(cacheDir, now, updatesBusy)) {
            val before = sizeOf(target)
            val removed = runCatching { remove(target) }.getOrElse { false }
            val after = sizeOf(target)
            freed += (before - after).coerceAtLeast(0L)
            if (!removed || target.exists()) failed += target.name
        }
        return Result(freedBytes = freed, failedNames = failed)
    }

    private fun targets(
        cacheDir: File,
        now: Long,
        updatesBusy: Boolean = false,
    ): List<File> {
        if (!cacheDir.isDirectory) return emptyList()
        val result = mutableListOf<File>()
        WHOLE_DIRS.forEach { name -> File(cacheDir, name).takeIf { it.exists() }?.let(result::add) }
        // 更新下载目录：正在下载时整目录保留；空闲时只清陈旧文件（刚下好的安装包留给安装器）。
        val updatesDir = File(cacheDir, UPDATE_DIR)
        if (!updatesBusy && updatesDir.exists()) {
            updatesDir.listFiles()?.forEach { child ->
                val modified = child.lastModified()
                if (modified > 0L && now - modified > SHARED_TTL_MS) result += child
            }
        }
        cacheDir.listFiles()?.forEach { child ->
            if (TEMP_PREFIXES.any { child.name.startsWith(it) }) result += child
        }
        SHARED_TTL_DIRS.forEach { name ->
            File(cacheDir, name).listFiles()?.forEach { child ->
                val modified = child.lastModified()
                // 24 小时内刚生成/复制的副本可能仍被外部应用读取，保留；陈旧残留才清理
                if (modified > 0L && now - modified > SHARED_TTL_MS) result += child
            }
        }
        return result
    }

    private fun sizeOf(file: File): Long =
        when {
            !file.exists() -> 0L
            file.isFile -> file.length()
            else -> file.listFiles()?.sumOf(::sizeOf) ?: 0L
        }
}
