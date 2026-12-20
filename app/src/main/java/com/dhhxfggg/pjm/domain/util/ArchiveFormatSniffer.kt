package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream

/**
 * 压缩包真实格式判定：先看文件头魔数（改名、错后缀、物化临时名都认得出），
 * 认不出时才退回按原始文件名猜。所有「该走 7z / RAR / ZIP 哪条通道」的决策都收在这里。
 */
internal object ArchiveFormatSniffer {
    private const val HEAD_BYTES = 8

    /** 已落盘文件：魔数优先，文件名兜底（认不出扩展名时默认 ZIP，供解压通道用）。 */
    fun resolve(
        file: File,
        fallbackName: String = file.name,
    ): SevenZipUtils.ArchiveFormat = sniffOrNull(file) ?: SevenZipUtils.formatOf(fallbackName)

    /**
     * 已落盘文件：只认 7z/RAR/ZIP 三种真实格式（魔数优先，扩展名兜底）。
     * 认不出返回 null —— 浏览/单条目解压只支持这三种，不能把陌生文件默认当 ZIP。
     */
    fun sniffOrNull(file: File): SevenZipUtils.ArchiveFormat? =
        SevenZipUtils.sniffFormatOfFile(file)
            ?: when (file.extension.lowercase()) {
                "zip" -> SevenZipUtils.ArchiveFormat.ZIP
                "7z" -> SevenZipUtils.ArchiveFormat.SEVEN_Z
                "rar" -> SevenZipUtils.ArchiveFormat.RAR
                else -> null
            }

    /** 尚未物化的 URI：`file://` 嗅探本地文件，`content://` 读头部字节；读不到再按名字。 */
    fun resolve(
        context: Context,
        uri: Uri,
        fileName: String,
    ): SevenZipUtils.ArchiveFormat {
        if (uri.scheme == "file") {
            uri.path?.let { path -> SevenZipUtils.sniffFormatOfFile(File(path))?.let { return it } }
            return SevenZipUtils.formatOf(fileName)
        }
        return sniffFormatOfUri(context, uri) ?: SevenZipUtils.formatOf(fileName)
    }

    /** 只读 URI 开头若干字节判魔数；读不到返回 null。 */
    fun sniffFormatOfUri(
        context: Context,
        uri: Uri,
    ): SevenZipUtils.ArchiveFormat? {
        val (head, read) = readHead(context, uri)
        if (read <= 0) return null
        return SevenZipUtils.sniffFormat(head, read)
    }

    /** 失败分类用的魔数嗅探：file:// 直接读本地文件，content:// 走 ContentResolver。 */
    fun looksLikeArchive(
        context: Context,
        uri: Uri,
    ): Boolean =
        if (uri.scheme == "file") {
            uri.path?.let { SevenZipUtils.looksLikeArchiveFile(File(it)) } ?: false
        } else {
            SevenZipUtils.looksLikeArchive(context, uri)
        }

    private fun readHead(
        context: Context,
        uri: Uri,
    ): Pair<ByteArray, Int> {
        val head = ByteArray(HEAD_BYTES)
        val read =
            try {
                context.contentResolver.openInputStream(uri)?.use { stream -> readFully(stream, head) } ?: 0
            } catch (_: Exception) {
                0
            }
        return head to read
    }

    private fun readFully(
        stream: InputStream,
        head: ByteArray,
    ): Int {
        var total = 0
        while (total < head.size) {
            val n = stream.read(head, total, head.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }
}
