@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.domain.util

import com.dhhxfggg.pjm.R
import java.io.InputStream
import java.io.PushbackInputStream

/**
 * tar / tar.gz(tgz) / tar.bz2 / tar.xz 与单文件 gz/bz2/xz 纯解压通道（无加密概念）。
 *
 * 按内层真实魔数判断是 tar 归档还是单文件压缩，全部流式解码。
 */
internal object TarLikeArchiveExtractor {
    /** 是否为 tar 家族文件名（.tar / .tar.gz / .tgz / .tar.bz2 / .tbz2 / .tbz / .tar.xz / .txz） */
    fun isTarLikeName(fileName: String): Boolean = TAR_SUFFIXES.any { fileName.lowercase().endsWith(it) }

    /** 是否为单文件压缩（.gz / .bz2 / .xz 而非 .tar.*） */
    fun isSingleCompressedName(fileName: String): Boolean = !isTarLikeName(fileName) && SINGLE_SUFFIXES.any { fileName.lowercase().endsWith(it) }

    /** 魔数识别 gzip/bzip2/xz 压缩流（tar 本身由 [looksLikeTarMagic] 判断） */
    fun sniffFormat(
        head: ByteArray,
        read: Int,
    ): SevenZipUtils.ArchiveFormat? =
        when {
            read >= 2 && (head[0].toInt() and 0xFF) == 0x1F && (head[1].toInt() and 0xFF) == 0x8B ->
                SevenZipUtils.ArchiveFormat.TAR_GZ
            read >= 3 && head[0] == 'B'.code.toByte() && head[1] == 'Z'.code.toByte() && head[2] == 'h'.code.toByte() ->
                SevenZipUtils.ArchiveFormat.TAR_BZ2
            read >= 6 &&
                head[0] == 0xFD.toByte() &&
                head[1] == '7'.code.toByte() &&
                head[2] == 'z'.code.toByte() &&
                head[3] == 'X'.code.toByte() &&
                head[4] == 'Z'.code.toByte() &&
                head[5] == 0.toByte() ->
                SevenZipUtils.ArchiveFormat.TAR_XZ
            else -> null
        }

    fun looksLikeTarMagic(
        head: ByteArray,
        read: Int,
    ): Boolean {
        if (read >= 262 && String(head, 257, 5, Charsets.US_ASCII) == "ustar") return true
        if (read < 512) return false
        // 兼容老式 v7 tar（无 ustar 魔数）：核对 POSIX 512 字节块校验和（字段 148..155 按空格计）
        val rawSum =
            head
                .sliceArray(148 until 156)
                .dropLast(2)
                .joinToString("") { ((it.toInt() and 0xFF).toChar()).toString() }
                .trim(' ', '\u0000')
        if (rawSum.isEmpty() || !rawSum.all { it in '0'..'7' }) return false
        val stored = rawSum.toIntOrNull(8) ?: return false
        var sum = 0
        for (i in 0 until 512) sum += if (i in 148..155) 32 else (head[i].toInt() and 0xFF)
        return stored == sum
    }

    suspend fun extract(
        context: android.content.Context?,
        format: SevenZipUtils.ArchiveFormat,
        fileName: String,
        input: InputStream,
        onStatus: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        extractStreaming(context, format, fileName, input, onStatus) { name, _, stream ->
            onEntry(name, stream)
            true
        }
    }

    /**
     * 流式扫描：条目回调返回 `true` 继续读下一条目，返回 `false` **立即停止**遍历并关闭流（不再触碰后续损坏数据）。
     * 第二个回调参数是该条目在头部声明的原始字节大小。
     */
    suspend fun extractStreaming(
        context: android.content.Context?,
        format: SevenZipUtils.ArchiveFormat,
        fileName: String,
        input: InputStream,
        onStatus: (String) -> Unit,
        singleStreamDeclaredSize: Long = -1L,
        onEntry: suspend (name: String, declaredSize: Long, stream: InputStream) -> Boolean,
    ) {
        val outer = PushbackInputStream(input.buffered(), 600)
        outer.use { pb ->
            val head = readAndPushBack(pb)
            when (val streamKind = sniffFormat(head, head.size)) {
                SevenZipUtils.ArchiveFormat.TAR_GZ ->
                    extractDecoded(
                        context,
                        fileName,
                        org.apache.commons.compress.compressors.gzip
                            .GzipCompressorInputStream(pb, true),
                        onStatus,
                        singleStreamDeclaredSize,
                        onEntry,
                    )
                SevenZipUtils.ArchiveFormat.TAR_BZ2 ->
                    extractDecoded(
                        context,
                        fileName,
                        org.apache.commons.compress.compressors.bzip2
                            .BZip2CompressorInputStream(pb),
                        onStatus,
                        singleStreamDeclaredSize,
                        onEntry,
                    )
                SevenZipUtils.ArchiveFormat.TAR_XZ ->
                    extractDecoded(
                        context,
                        fileName,
                        org.apache.commons.compress.compressors.xz
                            .XZCompressorInputStream(pb),
                        onStatus,
                        singleStreamDeclaredSize,
                        onEntry,
                    )
                else -> {
                    if (format == SevenZipUtils.ArchiveFormat.TAR || looksLikeTarMagic(head, head.size)) {
                        extractTar(pb, onStatus, onEntry)
                    } else {
                        throw java.io.IOException("不是可识别的 tar/gz/bz2/xz 格式: $streamKind")
                    }
                }
            }
        }
    }

    private fun readAndPushBack(pb: PushbackInputStream): ByteArray {
        val head = ByteArray(600)
        var n = 0
        while (n < head.size) {
            val r = pb.read(head, n, head.size - n)
            if (r <= 0) break
            n += r
        }
        if (n > 0) pb.unread(head, 0, n)
        return if (n == head.size) head else head.copyOf(n)
    }

    private suspend fun extractDecoded(
        context: android.content.Context?,
        fileName: String,
        decoded: InputStream,
        onStatus: (String) -> Unit,
        singleStreamDeclaredSize: Long,
        onEntry: suspend (String, Long, InputStream) -> Boolean,
    ) {
        decoded.use { stream ->
            PushbackInputStream(stream, 600).use { inner ->
                val head = readAndPushBack(inner)
                if (looksLikeTarMagic(head, head.size)) {
                    extractTar(inner, onStatus, onEntry)
                } else {
                    val outName = fileName.replace(Regex("\\.(gz|bz2|xz)$", RegexOption.IGNORE_CASE), "").ifBlank { "unnamed" }
                    onStatus(context?.getString(R.string.status_extracting, outName) ?: outName)
                    onEntry(outName, singleStreamDeclaredSize, nonClosing(inner))
                }
            }
        }
    }

    private suspend fun extractTar(
        source: InputStream,
        onStatus: (String) -> Unit,
        onEntry: suspend (String, Long, InputStream) -> Boolean,
    ) {
        org.apache.commons.compress.archivers.tar
            .TarArchiveInputStream(source, 10240, 512, Charsets.UTF_8.name(), true)
            .use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val rawName = entry.name ?: "unk"
                        onStatus(rawName)
                        // 不关闭底层流：调用方 digestFileToEntity 会 close 流，直接传 tar 会把整个归档关掉
                        val shouldContinue = onEntry(rawName, entry.size.coerceAtLeast(0L), nonClosing(tar))
                        if (!shouldContinue) return
                    }
                    entry = tar.nextEntry
                }
            }
    }

    private fun nonClosing(stream: InputStream): InputStream =
        object : java.io.FilterInputStream(stream) {
            override fun close() {}
        }

    /** 列出 tar/gz/bz2/xz 内的文件条目（用 tar 头声明的 size，不逐字节读取条目内容） */
    fun listEntries(
        file: java.io.File,
        format: SevenZipUtils.ArchiveFormat,
    ): List<ArchiveBrowser.ArchiveEntry> {
        val out = mutableListOf<ArchiveBrowser.ArchiveEntry>()
        kotlinx.coroutines.runBlocking {
            val singleSize = gzipIsizeOrUnknown(file)
            extractStreaming(null, format, file.name, file.inputStream(), onStatus = {}, singleStreamDeclaredSize = singleSize) { name, declaredSize, _ ->
                val normalized = name.replace('\\', '/').trimStart('/')
                if (normalized.isNotEmpty()) {
                    out.add(ArchiveBrowser.ArchiveEntry(path = normalized, size = declaredSize.coerceAtLeast(0L), isDirectory = false, ordinal = out.size))
                }
                true
            }
        }
        return out
    }

    /** 把指定单个条目解到 [target]，超过 [maxBytes] 立即中止；找到并写完后**立即停止**，不受后续坏条目影响 */
    fun extractToFile(
        file: java.io.File,
        format: SevenZipUtils.ArchiveFormat,
        entryPath: String,
        target: java.io.File,
        maxBytes: Long,
        entryOrdinal: Int = -1,
    ): Boolean {
        var found = false
        var index = 0
        try {
            kotlinx.coroutines.runBlocking {
                val singleSize = gzipIsizeOrUnknown(file)
                extractStreaming(null, format, file.name, file.inputStream(), onStatus = {}, singleStreamDeclaredSize = singleSize) { name, declaredSize, input ->
                    val ordinalHit = entryOrdinal >= 0 && index == entryOrdinal
                    val nameHit = name.replace('\\', '/').trimStart('/') == entryPath
                    index++
                    if ((ordinalHit || (entryOrdinal < 0 && nameHit)) && !found) {
                        if (declaredSize > maxBytes) return@extractStreaming false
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
                        return@extractStreaming false // 找到并解完目标，立即停止遍历
                    }
                    true
                }
            }
        } catch (_: Exception) {
            target.delete()
            return false
        }
        if (!found) target.delete()
        return found && target.exists()
    }

    /** 读取 gzip 尾部 4 字节 ISIZE（小端无符号），用于单文件压缩条目的展示大小；非 gzip 返回 -1 */
    private fun gzipIsizeOrUnknown(file: java.io.File): Long {
        if (file.length() < 4L) return -1L
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(2)
                raf.readFully(head)
                if ((head[0].toInt() and 0xFF) != 0x1F || (head[1].toInt() and 0xFF) != 0x8B) return@runCatching -1L
                raf.seek(file.length() - 4L)
                val b = ByteArray(4)
                raf.readFully(b)
                (b[0].toLong() and 0xFF) or ((b[1].toLong() and 0xFF) shl 8) or ((b[2].toLong() and 0xFF) shl 8) or ((b[3].toLong() and 0xFF) shl 24)
            }
        }.getOrDefault(-1L)
    }

    private val TAR_SUFFIXES =
        listOf(".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tbz", ".tar.xz", ".txz")
    private val SINGLE_SUFFIXES = listOf(".gz", ".bz2", ".xz")
}
