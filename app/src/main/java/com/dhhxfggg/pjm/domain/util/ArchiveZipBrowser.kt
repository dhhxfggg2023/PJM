package com.dhhxfggg.pjm.domain.util

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import java.io.File
import java.io.InputStream

/**
 * ZIP 只读浏览协作者（从 [ArchiveBrowser] 拆出，负责列目录与单条目解压）。
 *
 * 条目名统一走 [ZipCharsetProbe.displayName]（commons-compress 中央目录 rawName 解码），
 * 不再用 zip4j 的 `fileName`（zip4j 对未置 UTF-8 标志的文件名硬编码 CP437，会把 GBK 中文名显示成乱码）；
 * 取字节时按中央目录下标对应 zip4j `FileHeader` 实例，借助 zip4j 原生支持 ZipCrypto / AES / CRC 校验。
 */
internal object ArchiveZipBrowser {
    fun listZip(
        file: File,
        password: String?,
    ): ArchiveBrowser.Listing {
        val z4j = if (password != null) ZipFile(file, password.toCharArray()) else ZipFile(file)
        val headers =
            try {
                z4j.getFileHeaders()
            } catch (e: Exception) {
                if (ArchiveBrowser.isPasswordFailure(e)) return ArchiveBrowser.Listing.Failed(ArchiveBrowser.REASON_NEED_PASSWORD)
                throw e
            }
        val encryptedAny = headers.any { !it.isDirectory && it.isEncrypted }
        return try {
            org.apache.commons.compress.archivers.zip.ZipFile
                .builder()
                .setFile(file)
                .setUseUnicodeExtraFields(false)
                .get()
                .use { ccZip ->
                    val list = mutableListOf<ArchiveBrowser.ArchiveEntry>()
                    val it = ccZip.entries
                    while (it.hasMoreElements()) {
                        val e = it.nextElement()
                        val name = ZipCharsetProbe.displayName(e).replace('\\', '/')
                        list.add(
                            ArchiveBrowser.ArchiveEntry(
                                path = name,
                                size = e.size.coerceAtLeast(0L),
                                isDirectory = e.isDirectory || name.endsWith('/'),
                            ),
                        )
                    }
                    ArchiveBrowser.Listing.Ok(list, encrypted = encryptedAny)
                }
        } catch (e: Exception) {
            // commons-compress 打不开中央目录时退回 zip4j 的名字（总比直接报错好）
            val fallback =
                headers.map {
                    val n = it.fileName.replace('\\', '/')
                    ArchiveBrowser.ArchiveEntry(path = n, size = it.uncompressedSize.coerceAtLeast(0L), isDirectory = it.isDirectory || n.endsWith('/'))
                }
            ArchiveBrowser.Listing.Ok(fallback, encrypted = encryptedAny)
        }
    }

    fun extractZipEntry(
        archive: File,
        entryPath: String,
        target: File,
        password: String?,
    ): Boolean {
        val z4j = if (password != null) ZipFile(archive, password.toCharArray()) else ZipFile(archive)
        val headers = z4j.getFileHeaders()
        // 先在 commons-compress 解码出的权威文件名里按下标匹配；匹配不到再回退 zip4j 原名（兼容直接传原始名的旧调用）
        val index = findDecodedIndex(archive, headers, entryPath)
        val header = index?.let { headers.getOrNull(it) } ?: return false
        if (header.uncompressedSize > MAX_ENTRY_BYTES) return false
        return try {
            z4j.getInputStream(header).use { input -> copyBounded(input, target) }
        } catch (e: Exception) {
            target.delete()
            if (isZipPasswordException(e)) throw SevenZipUtils.EncryptedArchiveException(archive.name) else throw e
        }
    }

    private fun findDecodedIndex(
        archive: File,
        headers: List<net.lingala.zip4j.model.FileHeader>,
        entryPath: String,
    ): Int? {
        val target = entryPath.replace('\\', '/')
        runCatching {
            org.apache.commons.compress.archivers.zip.ZipFile
                .builder()
                .setFile(archive)
                .setUseUnicodeExtraFields(false)
                .get()
                .use { ccZip ->
                    val decoded = mutableListOf<String>()
                    val it = ccZip.entries
                    while (it.hasMoreElements()) decoded.add(ZipCharsetProbe.displayName(it.nextElement()).replace('\\', '/'))
                    val hit = decoded.indexOfFirst { it == target }
                    if (hit >= 0 && hit < headers.size) return hit
                    // 反斜杠与正斜杠差异的兜底匹配
                    val loose = decoded.indexOfFirst { it.replace('\\', '/') == target }
                    if (loose >= 0 && loose < headers.size) return loose
                }
        }
        // 非目录条目过滤后再对齐下标：commons-compress 与 zip4j 都包含目录条目，按顺序位置对齐
        val rawIdx = headers.indexOfFirst { it.fileName.replace('\\', '/') == target }
        return if (rawIdx >= 0) rawIdx else null
    }

    internal fun isZipPasswordException(e: Throwable): Boolean {
        var cur: Throwable? = e
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is ZipException) {
                val t = cur.type
                if (t == ZipException.Type.WRONG_PASSWORD ||
                    t == ZipException.Type.CHECKSUM_MISMATCH ||
                    t == ZipException.Type.UNSUPPORTED_ENCRYPTION
                ) {
                    return true
                }
            }
            val s = (cur.javaClass.simpleName + " " + cur.message.orEmpty()).lowercase()
            if (s.contains("password") || s.contains("decrypt") || s.contains("aes") || s.contains("mac")) return true
            if (cur.cause === cur) break
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun copyBounded(
        input: InputStream,
        target: File,
    ): Boolean {
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        target.outputStream().use { out ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_ENTRY_BYTES) return false
                out.write(buffer, 0, n)
            }
        }
        return true
    }

    private const val MAX_ENTRY_BYTES = 200L * 1024 * 1024
}
