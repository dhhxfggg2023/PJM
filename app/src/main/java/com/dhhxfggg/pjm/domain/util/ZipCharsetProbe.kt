package com.dhhxfggg.pjm.domain.util

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.CRC32

/**
 * ZIP 文件名与加密标志探测（明文与加密路径共用的权威实现）。
 *
 * 解码优先级：
 * 1. 通用位 11（UTF-8 / EFS 标志）→ 直接按 UTF-8 解码原始字节；
 * 2. 0x7075 Unicode Path 额外字段 → 仅当 `CRC32(rawName) == nameCRC32` 才信任；
 * 3. 无标志 → 先严格 UTF-8 解码（`CodingErrorAction.REPORT`），失败再回退 GBK。
 */
internal object ZipCharsetProbe {
    private val GBK: Charset? = runCatching { Charset.forName("GBK") }.getOrNull()

    /** 0x7075 额外字段数据（去掉 4 字节 tag/size 头） */
    data class ExtraRecord(
        val header: Long,
        val data: ByteArray,
    )

    fun hasUtf8Flag(entry: ZipArchiveEntry): Boolean = entry.generalPurposeBit.usesUTF8ForNames()

    fun hasEncryptionFlag(entry: ZipArchiveEntry): Boolean = !entry.isDirectory && entry.generalPurposeBit.usesEncryption()

    /** 中央目录里任一非目录条目带加密标志即视为需要密码 */
    fun needsPassword(zipFile: ZipFile): Boolean {
        val entries = zipFile.entries
        while (entries.hasMoreElements()) {
            if (hasEncryptionFlag(entries.nextElement())) return true
        }
        return false
    }

    fun displayName(entry: ZipArchiveEntry): String {
        val raw = entry.name ?: return "unk"
        val bytes = entry.rawName ?: return raw
        // 直接解析原始 TLV 字节（优先中央目录 extra，本地头 extra 合并兜底），
        // 保留 0x7075 字段里的原始 version 字节，避免解析器模型把非法 version 重建成 1。
        val cdExtra = entry.centralDirectoryExtra
        val localExtra = entry.localFileDataExtra
        val records =
            if (cdExtra != null || localExtra != null) {
                parseRawExtraFields(cdExtra) + parseRawExtraFields(localExtra)
            } else {
                emptyList()
            }
        return displayNameFromRaw(
            rawName = bytes,
            utf8Flag = hasUtf8Flag(entry),
            extraRecords = records,
        )
    }

    private fun parseRawExtraFields(extra: ByteArray?): List<ExtraRecord> {
        if (extra == null || extra.size < 4) return emptyList()
        val out = ArrayList<ExtraRecord>()
        var pos = 0
        while (pos + 4 <= extra.size) {
            val tag = (extra[pos].toLong() and 0xFF) or ((extra[pos + 1].toLong() and 0xFF) shl 8)
            val len = (extra[pos + 2].toInt() and 0xFF) or ((extra[pos + 3].toInt() and 0xFF) shl 8)
            pos += 4
            if (len < 0 || pos + len > extra.size) break
            out.add(ExtraRecord(tag, extra.copyOfRange(pos, pos + len)))
            pos += len
        }
        return out
    }

    fun displayNameFromRaw(
        rawName: ByteArray,
        utf8Flag: Boolean,
        extraRecords: List<ExtraRecord>,
    ): String {
        if (utf8Flag) return decodeUtf8(rawName) ?: String(rawName, Charsets.UTF_8)
        return unicodeExtraNameFromRecords(extraRecords, rawName)
            ?: decodeUtf8OrGbk(rawName)
            ?: String(rawName, Charsets.UTF_8)
    }

    /** 解析 0x7075 数据体：`[version=1][nameCRC32:4B LE][utf8Name]`，严格核对 CRC */
    fun unicodeNameIfCrcMatches(
        data: ByteArray,
        rawName: ByteArray,
    ): String? {
        if (data.size < 5 || data[0].toInt() and 0xFF != 1) return null
        val expected =
            (data[1].toLong() and 0xFF) or
                ((data[2].toLong() and 0xFF) shl 8) or
                ((data[3].toLong() and 0xFF) shl 16) or
                ((data[4].toLong() and 0xFF) shl 24)
        val crc = CRC32()
        crc.update(rawName)
        if (crc.value != expected) return null
        return decodeUtf8(data.copyOfRange(5, data.size))
    }

    private fun unicodeExtraNameFromRecords(
        records: List<ExtraRecord>,
        rawName: ByteArray,
    ): String? {
        val rec = records.firstOrNull { it.header == 0x7075L } ?: return null
        return unicodeNameIfCrcMatches(rec.data, rawName)
    }

    private fun decodeUtf8OrGbk(bytes: ByteArray): String? =
        decodeUtf8(bytes) ?: GBK?.let { charset ->
            runCatching { String(bytes, charset) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() && !it.contains('\uFFFD') }
        }

    /** 严格 UTF-8 解码：有任何坏字节序列就返回 null */
    fun decodeUtf8(bytes: ByteArray): String? =
        try {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .takeIf { it.isNotBlank() }
        } catch (_: CharacterCodingException) {
            null
        }
}
