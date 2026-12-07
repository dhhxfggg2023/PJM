package com.dhhxfggg.pjm.domain.reader

/**
 * MOBI / PRC（老 Kindle 格式）→ 段落。
 *
 * ### 格式结构（只做读文本需要的那几层）
 * 1. **PalmDB 容器**：78 字节头 + 记录索引表（每条 8 字节：偏移 4 + 属性 4）；
 * 2. **记录 0** 是 PalmDOC 头（16 字节）+ MOBI 头（`MOBI` 魔数起）；
 * 3. 正文是**记录 1..N 的拼接**，每条记录用 PalmDOC 压缩（通常是 LZ77 变体，`compression=2`）；
 * 4. 文本编码由 MOBI 头的 codepage 字段决定（1252 = CP1252，65001 = UTF-8）。
 *
 * ### 明确不支持
 * 有 DRM 的 MOBI（`EXTH` 里带 100/101 两个加密记录标志）直接拒绝：
 * 解密需要 Kindle 的算法和用户密钥，做不到就不假装能做。
 * 返回 null 让上层报「打不开」，比解出一堆乱码好。
 */
object MobiText {
    /** PalmDB 头长度 */
    private const val PALMDB_HEADER = 78

    /** 单条记录的原始大小上限（MOBI 规范里记录最大 4096 未压缩） */
    private const val MAX_RECORD_BYTES = 1 shl 20

    /** 解压后正文总长度上限，防压缩炸弹 */
    private const val MAX_TEXT_BYTES = 64 * 1024 * 1024

    /** 解析结果 */
    data class Content(
        val paragraphs: List<String>,
        val title: String?,
        val author: String?,
    )

    /**
     * 解析 MOBI 字节；不是 MOBI 或有 DRM 时返回 null。
     */
    fun read(bytes: ByteArray): Content? {
        if (bytes.size < PALMDB_HEADER + 16) return null
        val name = readPalmName(bytes)
        val recordCount = readU16(bytes, 76)
        if (recordCount <= 0) return null
        val offsets = readRecordOffsets(bytes, recordCount) ?: return null

        val record0 = offsets[0]?.let { slice(bytes, it) } ?: return null
        if (record0.size < 16) return null
        val compression = readU16(record0, 0)

        // MOBI 头：从记录 0 的偏移 16 开始，以 "MOBI" 开头
        val mobi = readMobiHeader(record0)
        // 加密正文解不开：明确失败，不输出乱码
        if (mobi.drmProtected) return null

        // 正文：记录 1 起全部拼接后解压
        val out = java.io.ByteArrayOutputStream()
        for (i in 1 until offsets.size) {
            val start = offsets[i] ?: continue
            val end = if (i + 1 < offsets.size) (offsets[i + 1] ?: bytes.size) else bytes.size
            if (end <= start || start >= bytes.size) continue
            val record = bytes.copyOfRange(start, minOf(end, bytes.size))
            val plain =
                when (compression) {
                    1 -> record // 未压缩
                    2 -> palmDocDecompress(record) ?: return null
                    // HUFF/CDIC（17480）没有实现：解出来必然是乱码，明确失败
                    else -> return null
                }
            if (out.size() + plain.size > MAX_TEXT_BYTES) break
            out.write(plain)
        }
        if (out.size() == 0) return null

        val raw = out.toByteArray()
        val text = decodeMobiText(raw, mobi.codepage)
        if (text.isBlank()) return null

        val paragraphs = toParagraphs(text)
        if (paragraphs.isEmpty()) return null
        return Content(
            paragraphs = paragraphs,
            title = mobi.title ?: name,
            author = mobi.author,
        )
    }

    // ---------------- PalmDB ----------------

    private fun readPalmName(bytes: ByteArray): String? {
        // 32 字节名字，以 NUL 结尾
        val end = (0 until minOf(32, bytes.size)).firstOrNull { bytes[it] == 0.toByte() } ?: 32
        return runCatching { String(bytes, 0, end, Charsets.ISO_8859_1).trim() }.getOrNull()?.ifBlank { null }
    }

    /**
     * 记录索引表：从 78 字节开始，每条 8 字节（偏移 4 字节 + 属性 4 字节）。
     *
     * @return 每条记录的起始偏移；越界的条目为 null
     */
    private fun readRecordOffsets(
        bytes: ByteArray,
        count: Int,
    ): List<Int?>? {
        val tableEnd = PALMDB_HEADER + count * 8
        if (tableEnd > bytes.size) return null
        return (0 until count).map { i ->
            val off = readU32(bytes, PALMDB_HEADER + i * 8)
            off.takeIf { it in 0 until bytes.size }
        }
    }

    private fun slice(
        bytes: ByteArray,
        from: Int,
    ): ByteArray = bytes.copyOfRange(from, bytes.size)

    // ---------------- MOBI 头 ----------------

    private class MobiHeader(
        val codepage: Int = 1252,
        val drmProtected: Boolean = false,
        val title: String? = null,
        val author: String? = null,
    )

    /**
     * 读 MOBI 头。
     *
     * 记录 0 的布局：PalmDOC 头 16 字节 → MOBI 头（"MOBI" 4 + 头长 4 + ...）。
     * 文本编码在 MOBI 头偏移 0x0C（相对 "MOBI" 之后 8 字节处）。
     */
    private fun readMobiHeader(record0: ByteArray): MobiHeader {
        // "MOBI" 必须出现在记录 0 的 16..20
        if (record0.size < 32) return MobiHeader()
        if (String(record0, 16, 4, Charsets.US_ASCII) != "MOBI") return MobiHeader()

        val fullNameOffset = readU32(record0, 84).takeIf { it in 0 until record0.size }
        val fullNameLength = readU32(record0, 88).takeIf { it in 0..1024 }
        val title =
            if (fullNameOffset != null && fullNameLength != null && fullNameOffset + fullNameLength <= record0.size) {
                runCatching { String(record0, fullNameOffset, fullNameLength, Charsets.UTF_8).trim() }.getOrNull()?.ifBlank { null }
            } else {
                null
            }

        // 文本编码：MOBI 头偏移 12（相对记录 0 的 16 + 12 = 28）
        val cp = readU32(record0, 28)
        val codepage = if (cp in 1..65535) cp else 1252

        // EXTH 头：找 'EXTH'，取作者信息
        val exth = findExth(record0)
        val drm = hasDrm(record0)
        val author = exth?.let { readExthAuthor(it, record0) }

        return MobiHeader(codepage = codepage, drmProtected = drm, title = title, author = author)
    }

    /** EXTH 块在记录 0 里：'EXTH' + 长度 4 + 条数 4 + 若干 (类型 4 + 长度 4 + 内容) */
    private fun findExth(record0: ByteArray): Int? {
        val marker = "EXTH".toByteArray(Charsets.US_ASCII)
        for (i in 16 until record0.size - 4) {
            if (record0[i] == marker[0] &&
                record0[i + 1] == marker[1] &&
                record0[i + 2] == marker[2] &&
                record0[i + 3] == marker[3]
            ) {
                return i
            }
        }
        return null
    }

    /**
     * EXTH 记录遍历：`'EXTH' + 总长(4) + 条数(4)`，之后是若干 `类型(4) + 长度(4) + 内容`。
     *
     * @return (类型, 内容字节) 列表；结构不合法时返回 null
     */
    private fun readExthRecords(
        record0: ByteArray,
        exthStart: Int,
    ): List<Pair<Int, ByteArray>>? {
        if (exthStart + 12 > record0.size) return null
        val count = readU32(record0, exthStart + 8)
        // 条数上限：EXTH 头里声明的总长是最好的边界，先取它
        val totalLength = readU32(record0, exthStart + 4)
        if (count < 0 || count > 4096) return null
        val end = minOf(record0.size, exthStart + totalLength).takeIf { it > exthStart + 12 } ?: record0.size
        val out = ArrayList<Pair<Int, ByteArray>>(count)
        var pos = exthStart + 12
        repeat(count) {
            if (pos + 8 > end) return@repeat
            val type = readU32(record0, pos)
            val len = readU32(record0, pos + 4)
            if (len < 8 || pos + len > end) return@repeat
            out.add(type to record0.copyOfRange(pos + 8, pos + len))
            pos += len
        }
        return out
    }

    /**
     * 是否有 DRM。
     *
     * 判据是 **PalmDOC 头偏移 12 的加密类型字段**（0 = 未加密，
     * 1 = 老 Mobipocket 加密，2 = Mobipocket 加密）。这是规范位置，
     * 比在 EXTH 里猜记录号可靠 —— EXTH 的 100 号是**作者**，不是加密标志。
     *
     * 加密正文没有 Kindle 的密钥解不开：返回 null 让上层报「打不开」，
     * 比输出一堆乱码好。
     */
    private fun hasDrm(record0: ByteArray): Boolean = readU16(record0, 12) != 0

    /** EXTH 记录 100 是作者；517 也常用于作者 */
    private fun readExthAuthor(
        exthStart: Int,
        record0: ByteArray,
    ): String? {
        val records = readExthRecords(record0, exthStart) ?: return null
        val body =
            records.firstOrNull { it.first == 100 }?.second
                ?: records.firstOrNull { it.first == 517 }?.second
                ?: return null
        return runCatching { String(body, Charsets.UTF_8).trim() }.getOrNull()?.ifBlank { null }
    }

    // ---------------- PalmDOC 解压 ----------------

    /**
     * PalmDOC（LZ77 变体）解压。
     *
     * 规则：每个字节是「字面量」或「(距离, 长度) 对」：
     * - 0x00：字面量 0
     * - 0x01..0x08：后面跟 N 个原始字节
     * - 0x09..0x7F：字面量本身
     * - 0x80..0xBF：两个字节组成 (距离, 长度)，复制已解出的内容（可重叠）
     * - 0xC0..0xFF：空格 + (c XOR 0x80)
     */
    private fun palmDocDecompress(record: ByteArray): ByteArray? {
        if (record.size > MAX_RECORD_BYTES) return null
        val out = java.io.ByteArrayOutputStream(record.size * 4)
        var i = 0
        while (i < record.size) {
            val c = record[i].toInt() and 0xFF
            i++
            when {
                c == 0 -> out.write(0)
                c in 1..8 -> {
                    val n = c
                    if (i + n > record.size) return null
                    out.write(record, i, n)
                    i += n
                }
                c in 0x09..0x7F -> out.write(c)
                c in 0x80..0xBF -> {
                    if (i >= record.size) return null
                    val c2 = record[i].toInt() and 0xFF
                    i++
                    val pair = (c shl 8) or c2
                    // 距离 = (pair >> 3) & 0x7FF，长度 = (pair & 0x07) + 3
                    val distance = (pair shr 3) and 0x7FF
                    val length = (pair and 0x07) + 3
                    // 复制源可以落在「本次复制的区间内」（RLE 式重叠），
                    // 因此必须逐字节从**已解出的缓冲**里取，不能用一次性快照。
                    val start = out.size() - distance
                    if (distance <= 0 || start < 0) return null
                    val buf = out.toByteArray()
                    val growing = ArrayList<Byte>(length)
                    for (k in 0 until length) {
                        val idx = start + k
                        val value =
                            if (idx < buf.size) {
                                buf[idx]
                            } else {
                                // 重叠：取刚复制出来的那几个字节
                                growing[idx - buf.size]
                            }
                        growing.add(value)
                        out.write(value.toInt() and 0xFF)
                    }
                }
                else -> {
                    out.write(' '.code)
                    out.write(c xor 0x80)
                }
            }
        }
        return out.toByteArray()
    }

    // ---------------- 文本处理 ----------------

    private fun decodeMobiText(
        raw: ByteArray,
        codepage: Int,
    ): String {
        val cs =
            when (codepage) {
                65001 -> Charsets.UTF_8
                1252 -> charsetOr("windows-1252")
                936 -> charsetOr("GB18030")
                else -> Charsets.UTF_8
            }
        return runCatching { String(raw, cs) }.getOrDefault("")
    }

    private fun charsetOr(name: String): java.nio.charset.Charset = charsetOrNull(name) ?: Charsets.UTF_8

    private fun charsetOrNull(name: String): java.nio.charset.Charset? =
        try {
            java.nio.charset.Charset
                .forName(name)
        } catch (_: Exception) {
            null
        }

    /**
     * MOBI 正文 → 段落。
     *
     * MOBI 里是 HTML 片段（`<p>`、`<br>`、`<mbp:pagebreak>`），
     * 复用 [XmlText.toParagraphs] 剥标签，再按长度上限切分。
     */
    private fun toParagraphs(text: String): List<String> {
        // `<mbp:pagebreak/>` 是分页标记，转成段落边界
        val normalized = text.replace(Regex("(?i)<mbp:pagebreak[^>]*/?>"), "\n")
        return XmlText.toParagraphs(normalized)
    }

    // ---------------- 小端读取 ----------------

    private fun readU16(
        b: ByteArray,
        at: Int,
    ): Int = if (at + 1 < b.size) (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) else 0

    private fun readU32(
        b: ByteArray,
        at: Int,
    ): Int =
        if (at + 3 < b.size) {
            (b[at].toInt() and 0xFF) or
                ((b[at + 1].toInt() and 0xFF) shl 8) or
                ((b[at + 2].toInt() and 0xFF) shl 16) or
                ((b[at + 3].toInt() and 0xFF) shl 24)
        } else {
            0
        }
}
