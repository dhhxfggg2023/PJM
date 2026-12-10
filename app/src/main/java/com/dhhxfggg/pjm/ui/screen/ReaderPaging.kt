package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.key
import com.dhhxfggg.pjm.domain.reader.Paginator
import java.io.File

// 分页结果与页边界缓存的读写。
//
// 页边界缓存按「排版参数组合」落盘：同一本书换字号再换回来时直接读回旧边界，
// 不必重排整本。缓存键必须覆盖所有影响断行的参数 —— 少一个就会读到
// 另一种排版的结果，表现为页数对不上、跳页落错位置。

/**
 * 取出第 [pageIndex] 页的段落视图。
 *
 * 返回的是 `subList` 视图而不是副本：一本书有几千页时，预先给每页建副本
 * 会在打开瞬间产生几千个 List 与整本字符串引用复制，直接卡住首帧。
 * 视图只在本次组合内被读取，不持有跨帧引用，因此不用担心底层 List 变化。
 */
internal fun pageSlice(
    paragraphs: List<String>,
    starts: List<Int>,
    pageIndex: Int,
): List<String> {
    if (starts.isEmpty()) return emptyList()
    val from = starts.getOrNull(pageIndex) ?: return emptyList()
    val to = starts.getOrNull(pageIndex + 1) ?: paragraphs.size
    val safeFrom = from.coerceIn(0, paragraphs.size)
    val safeTo = to.coerceIn(safeFrom, paragraphs.size)
    return paragraphs.subList(safeFrom, safeTo)
}

/**
 * 段落下标 → 页下标，用于章节跳转。对页起始点做二分，复杂度 O(log n)。
 */
internal fun paragraphToPage(
    starts: List<Int>,
    paragraphIndex: Int,
): Int = Paginator.pageOf(starts, paragraphIndex)

internal fun percentOf(
    page: Int,
    total: Int,
): Int = if (total <= 0) 0 else ((page + 1) * 100 / total).coerceIn(0, 100)

/**
 * 书籍的稳定键：路径 → SHA-256 前 8 字节十六进制。
 *
 * 不用 `String.hashCode()`：它只有 32 位，库到万级时按生日问题碰撞概率已约 2%，
 * 两本书撞键就会共用阅读进度与书签集合，表现为打开 A 书跳到 B 书的位置。
 */
internal fun readerFileKey(path: String): String {
    val digest =
        java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(path.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(16)
    for (i in 0 until 8) {
        val v = digest[i].toInt() and 0xFF
        sb.append("0123456789abcdef"[v ushr 4])
        sb.append("0123456789abcdef"[v and 0x0F])
    }
    return sb.toString()
}

internal fun readerCacheKey(
    file: File,
    fontSize: Float,
    lineSpacing: Float,
    marginDp: Int,
    widthDp: Int,
    heightDp: Int,
    indentEm: Int = 0,
): String =
    listOf(
        "v9",
        readerFileKey(file.absolutePath),
        file.length(),
        file.lastModified(),
        fontSize,
        lineSpacing,
        marginDp,
        widthDp,
        heightDp,
        // 首行缩进会改变段落行数（首行可用宽度变窄），必须进 key：
        // 不进的话改了缩进后拿到的还是旧缩进下的分页边界。
        indentEm,
    ).joinToString("-")

internal fun readerCacheFile(
    context: android.content.Context,
    key: String,
): File {
    val dir = File(context.cacheDir, "reader_pages").apply { mkdirs() }
    // file.length()/lastModified() 已能区分绝大多数书，但 hashCode 只有 32 位，
    // 两本书参数撞 hash 且段落数相同会读错页边界。这里复用 readerFileKey 的 SHA-256：
    // 文件名仍是定长十六进制，缓存读取只校验段落数，不会把错误边界当成有效缓存。
    val digest =
        java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(16)
    for (i in 0 until 8) {
        val v = digest[i].toInt() and 0xFF
        sb.append("0123456789abcdef"[v ushr 4])
        sb.append("0123456789abcdef"[v and 0x0F])
    }
    return File(dir, "v8-" + sb.toString() + ".pag")
}

/** 只保留当前排版版本的 .pag 缓存，其余版本的文件不会被读取，启动时清掉以免占空间。 */
internal fun cleanStalePageCaches(context: android.content.Context) {
    val dir = File(context.cacheDir, "reader_pages")
    if (!dir.isDirectory) return
    dir.listFiles()?.forEach { file ->
        if (!file.name.startsWith("v8-")) runCatching { file.delete() }
    }
}

internal fun readPageCache(
    file: File,
    paragraphCount: Int,
): List<Int>? {
    if (!file.exists()) return null
    return runCatching {
        val lines = file.readLines()
        if (lines.size < 2) return null
        if (lines[0].toIntOrNull() != paragraphCount) return null
        if (lines[1].isBlank()) return null
        lines[1].split(',').mapNotNull { it.toIntOrNull() }.takeIf { it.isNotEmpty() }
    }.getOrNull()
}

internal fun writePageCache(
    file: File,
    paragraphCount: Int,
    starts: List<Int>,
) {
    runCatching {
        val dir = file.parentFile ?: return@runCatching
        // 只保留最近 40 本，避免缓存无限增长
        dir.listFiles()?.let { files ->
            if (files.size > 40) files.sortedBy { it.lastModified() }.take(files.size - 40).forEach { it.delete() }
        }
        file.writeText(paragraphCount.toString() + "\n" + starts.joinToString(",") + "\n")
    }
}
