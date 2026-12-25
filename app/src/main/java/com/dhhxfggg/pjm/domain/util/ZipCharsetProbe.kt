package com.dhhxfggg.pjm.domain.util

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile

/**
 * ZIP 明文/编码探测：决定是否值得尝试保存的密码，以及按什么字符集读文件名。
 *
 * zip4j 对未加密 ZIP 传入任意密码也会照常解出内容；若不先探测就逐个试密码本，
 * 每个无密码包都会被白试一遍并误报「使用了已保存的密码」。
 */
internal object ZipCharsetProbe {
    /** 明文 ZIP 用 UTF-8 解码失败时，尝试中文 Windows ZIP 常用的 GBK */
    private val FALLBACK_CHARSET =
        runCatching {
            java.nio.charset.Charset
                .forName("GBK")
        }.getOrNull()

    /** 条目头是否带 UTF-8 文件名标志（通用位 11） */
    fun hasUtf8Flag(entry: ZipArchiveEntry): Boolean = entry.generalPurposeBit.usesUTF8ForNames()

    /** 是否带加密标志（目录条目不算） */
    fun hasEncryptionFlag(entry: ZipArchiveEntry): Boolean = !entry.isDirectory && entry.generalPurposeBit.usesEncryption()

    /** ZIP 中央目录里只要有一个非目录条目带加密标志，就说明需要密码 */
    fun needsPassword(zipFile: ZipFile): Boolean {
        val entries = zipFile.entries
        while (entries.hasMoreElements()) {
            if (hasEncryptionFlag(entries.nextElement())) return true
        }
        return false
    }

    /**
     * 按 UTF-8 读出来的文件名是否真的合法（含 ASCII 直接通过）。
     * 无 UTF-8 标志的 GBK 中文名在 UTF-8 下会产生坏字节，解码器会报错。
     */
    fun isUtf8Name(raw: String): Boolean {
        if (raw.all { it.code < 0x80 }) return true
        val decoder = Charsets.UTF_8.newDecoder()
        return runCatching {
            decoder.decode(java.nio.ByteBuffer.wrap(raw.toByteArray(Charsets.ISO_8859_1)))
            true
        }.getOrDefault(false)
    }

    fun displayName(entry: ZipArchiveEntry): String {
        val raw = entry.name ?: return "unk"
        // 中央目录原始字节：无 UTF-8 标志时按 GBK 还原中文 Windows ZIP 文件名
        val rawBytes =
            entry.rawName?.let { bytes ->
                if (bytes.size >= 2 && bytes[0].toInt() == 0 && bytes[1].toInt() == 0) {
                    bytes.copyOfRange(2, bytes.size)
                } else {
                    bytes
                }
            }
        if (rawBytes != null) {
            if (hasUtf8Flag(entry)) {
                val decoded = String(rawBytes, Charsets.UTF_8)
                if (decoded.isNotBlank() && !decoded.contains('\uFFFD')) return decoded
            } else {
                val gbk = FALLBACK_CHARSET ?: Charsets.UTF_8
                val decoded = String(rawBytes, gbk)
                if (decoded.isNotBlank() && !decoded.contains('\uFFFD')) return decoded
            }
        }
        return raw
    }

    /** Unicode Path 额外字段（0x7075）：带 CRC 校验的可信 UTF-8 文件名，优先于 GBK 猜测 */
    fun unicodeExtraName(entry: ZipArchiveEntry): String? {
        val field = entry.getExtraField(org.apache.commons.compress.archivers.zip.UnicodePathExtraField.UPATH_ID)
        val unicode = field as? org.apache.commons.compress.archivers.zip.AbstractUnicodeExtraField ?: return null
        return unicode.unicodeName?.let { String(it, Charsets.UTF_8) }?.takeIf { it.isNotBlank() && !it.contains('\uFFFD') }
    }
}
