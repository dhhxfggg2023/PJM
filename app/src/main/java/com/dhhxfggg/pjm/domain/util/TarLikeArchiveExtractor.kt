package com.dhhxfggg.pjm.domain.util

import com.dhhxfggg.pjm.R
import java.io.InputStream

/**
 * tar / tar.gz(tgz) / tar.bz2 / tar.xz 纯解压通道（无加密概念）。
 *
 * 全部在内存中流式解码并交给 [onEntry]；由调用方负责条目级落盘与回滚。
 */
internal object TarLikeArchiveExtractor {
    /** 是否为 tar 家族文件名（.tar / .tar.gz / .tgz / .tar.bz2 / .tbz2 / .tar.xz / .txz） */
    fun isTarLikeName(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return TAR_SUFFIXES.any { lower.endsWith(it) }
    }

    /** 是否为单文件压缩（.gz / .bz2 / .xz 而非 .tar.*）：解出来是一个文件 */
    fun isSingleCompressedName(fileName: String): Boolean {
        val lower = fileName.lowercase()
        if (isTarLikeName(lower)) return false
        return SINGLE_SUFFIXES.any { lower.endsWith(it) }
    }

    /** 魔数识别 tar/gz/bz2/xz：扩展名被改名时也能走对通道 */
    fun sniffFormat(
        head: ByteArray,
        read: Int,
    ): SevenZipUtils.ArchiveFormat? {
        if (read >= 2 && (head[0].toInt() and 0xFF) == 0x1F && (head[1].toInt() and 0xFF) == 0x8B) {
            return SevenZipUtils.ArchiveFormat.TAR_GZ
        }
        if (read >= 3 && head[0] == 'B'.code.toByte() && head[1] == 'Z'.code.toByte() && head[2] == 'h'.code.toByte()) {
            return SevenZipUtils.ArchiveFormat.TAR_BZ2
        }
        if (read >= 6 &&
            head[0] == 0xFD.toByte() &&
            head[1] == '7'.code.toByte() &&
            head[2] == 'z'.code.toByte() &&
            head[3] == 'X'.code.toByte() &&
            head[4] == 'Z'.code.toByte() &&
            head[5] == 0.toByte()
        ) {
            return SevenZipUtils.ArchiveFormat.TAR_XZ
        }
        // ustar 魔数位于 tar 头偏移 257 处；短头则由调用方扩展名兜底
        return null
    }

    fun looksLikeTarMagic(
        head: ByteArray,
        read: Int,
    ): Boolean {
        if (read >= 262) {
            val magic = String(head, 257, 5, Charsets.US_ASCII)
            if (magic == "ustar") return true
        }
        return false
    }

    suspend fun extract(
        context: android.content.Context?,
        format: SevenZipUtils.ArchiveFormat,
        fileName: String,
        input: InputStream,
        onStatus: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        val pb = java.io.PushbackInputStream(input.buffered(), 600)
        pb.use { outer ->
            val head = ByteArray(600)
            var n = 0
            while (n < head.size) {
                val r = outer.read(head, n, head.size - n)
                if (r <= 0) break
                n += r
            }
            if (n > 0) outer.unread(head, 0, n)
            when (val streamKind = sniffFormat(head, n)) {
                SevenZipUtils.ArchiveFormat.TAR_GZ ->
                    extractDecoded(
                        context,
                        fileName,
                        org.apache.commons.compress.compressors.gzip
                            .GzipCompressorInputStream(outer, true),
                        onStatus,
                        onEntry,
                    )
                SevenZipUtils.ArchiveFormat.TAR_BZ2 ->
                    extractDecoded(
                        context,
                        fileName,
                        org.apache.commons.compress.compressors.bzip2
                            .BZip2CompressorInputStream(outer),
                        onStatus,
                        onEntry,
                    )
                SevenZipUtils.ArchiveFormat.TAR_XZ ->
                    extractDecoded(
                        context,
                        fileName,
                        org.apache.commons.compress.compressors.xz
                            .XZCompressorInputStream(outer),
                        onStatus,
                        onEntry,
                    )
                else -> {
                    if (format == SevenZipUtils.ArchiveFormat.TAR || looksLikeTarMagic(head, n)) {
                        extractTar(outer, onStatus, onEntry)
                    } else {
                        throw java.io.IOException("不是可识别的 tar/gz/bz2/xz 格式: $streamKind")
                    }
                }
            }
        }
    }

    private suspend fun extractDecoded(
        context: android.content.Context?,
        fileName: String,
        decoded: InputStream,
        onStatus: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        decoded.use { stream ->
            val inner = java.io.PushbackInputStream(stream, 600)
            inner.use { p ->
                val head = ByteArray(600)
                var n = 0
                while (n < head.size) {
                    val r = p.read(head, n, head.size - n)
                    if (r <= 0) break
                    n += r
                }
                if (n > 0) p.unread(head, 0, n)
                if (looksLikeTarMagic(head, n)) {
                    extractTar(p, onStatus, onEntry)
                } else {
                    extractSingleCompressed(context, fileName, p, onStatus, onEntry)
                }
            }
        }
    }

    private suspend fun extractSingleCompressed(
        context: android.content.Context?,
        fileName: String,
        decoded: InputStream,
        onStatus: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        val outName =
            fileName
                .replace(Regex("\\.(gz|bz2|xz)$", RegexOption.IGNORE_CASE), "")
                .ifBlank { "unnamed" }
        onStatus(context?.getString(R.string.status_extracting, outName) ?: outName)
        onEntry(outName, nonClosing(decoded))
    }

    private suspend fun extractTar(
        source: InputStream,
        onStatus: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        // 同时试 UTF-8（Linux/现代工具默认）——TarArchiveInputStream 对非法 UTF-8 会按 lenient 回退字节串
        org.apache.commons.compress.archivers.tar
            .TarArchiveInputStream(
                source,
                10240,
                512,
                Charsets.UTF_8.name(),
                true,
            ).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val rawName = entry.name ?: "unk"
                        onStatus(rawName)
                        // 必须给「不关闭底层」的视图：调用方 digestFileToEntity 会主动 close 输入流，
                        // 若直接传 tar 自身，第 1 个条目结束就会把 TarArchiveInputStream 关掉，第 2 个条目抛 Stream closed。
                        onEntry(rawName, nonClosing(tar))
                    }
                    entry = tar.nextEntry
                }
            }
    }

    private fun nonClosing(stream: InputStream): InputStream =
        object : java.io.FilterInputStream(stream) {
            override fun close() {
                // 由本类的 use{} 统一关闭底层流；调用方读完关流时只排空缓冲，不影响下一条目
            }
        }

    /** 列出 tar/gz/bz2/xz 内的文件条目（供 ArchiveBrowser 浏览目录） */
    fun listEntries(
        file: java.io.File,
        format: SevenZipUtils.ArchiveFormat,
    ): List<ArchiveBrowser.ArchiveEntry> {
        val out = mutableListOf<ArchiveBrowser.ArchiveEntry>()
        kotlinx.coroutines.runBlocking {
            extract(
                context = null,
                format = format,
                fileName = file.name,
                input = file.inputStream(),
                onStatus = {},
            ) { name, input ->
                val normalized = name.replace('\\', '/').trimStart('/')
                if (normalized.isNotEmpty()) {
                    var total = 0L
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                    }
                    out.add(ArchiveBrowser.ArchiveEntry(path = normalized, size = total, isDirectory = false))
                }
            }
        }
        return out
    }

    /** 把指定单个条目解到 [target]，超过 [maxBytes] 立即中止（供 ArchiveBrowser 预览） */
    fun extractToFile(
        file: java.io.File,
        format: SevenZipUtils.ArchiveFormat,
        entryPath: String,
        target: java.io.File,
        maxBytes: Long,
    ): Boolean {
        var found = false
        try {
            kotlinx.coroutines.runBlocking {
                extract(
                    context = null,
                    format = format,
                    fileName = file.name,
                    input = file.inputStream(),
                    onStatus = {},
                ) { name, input ->
                    if (!found && name.replace('\\', '/').trimStart('/') == entryPath) {
                        found = true
                        var total = 0L
                        val buf = ByteArray(65536)
                        target.outputStream().use { out ->
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > maxBytes) throw java.io.IOException("entry exceeds maxBytes")
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            target.delete()
            return false
        }
        if (!found) target.delete()
        return found && target.exists()
    }

    private val TAR_SUFFIXES =
        listOf(".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tbz", ".tar.xz", ".txz")
    private val SINGLE_SUFFIXES = listOf(".gz", ".bz2", ".xz")
}
