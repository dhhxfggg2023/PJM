package com.dhhxfggg.pjm.domain.reader

import java.io.File
import java.nio.charset.Charset

/**
 * 文本编码识别。
 *
 * 中文 txt 的现实情况：GBK/GB18030 占很大比例；UTF-16 有 BOM 时好认，
 * 没有 BOM 的 UTF-16 和纯 ASCII 又长得像。这里的策略是「先看 BOM，再看字节规律，
 * 最后用候选编码解码后比谁更像正常中文」—— 「UTF-8 失败才退回 GBK」不够，
 * 那还会把 UTF-8 里的少数替换字符误判成 GBK 从而整本乱码。
 */
object TextDecoding {
    /**
     * 解码失败时的替换字符（U+FFFD）。
     *
     * 写成常量而不是字面量：源码里的真替换字符会被编码守卫当成
     * 「这个文件的中文曾被按错编码处理」而拒绝构建。
     */
    private const val REPLACEMENT_CHAR = '\uFFFD'

    /**
     * UTF-8 合法字节占比的下限：达到它就认为整体是 UTF-8。
     *
     * 85% 的意思是「最多 15% 的字节不合法」。
     * 一个坏字节最多影响 4 字节，短文件里占比会偏高
     * （39 字节里一个坏字节就吃掉约 10%），所以门槛不能定得太高；
     * 而 GB18030 / UTF-16 中文的字节在 UTF-8 下合法占比远低于此。
     */
    private const val MIN_UTF8_VALID_BYTE_RATIO = 0.85

    /**
     * 认定「这是 UTF-16 的中文」所需的汉字码点占比。
     *
     * 中文正文里汉字占九成以上，标点只占几个百分点；
     * 而 ASCII 文本被误读成 UTF-16 后，码点落在汉字区的不到 0.6%。
     * 50% 稳稳落在两者之间。
     */
    private const val CJK_RATIO_FOR_UTF16 = 0.5

    /**
     * 一段文本里「像正常内容」的得分：常用字符加分，控制字符与替换字符大幅扣分。
     *
     * 判定必须带**结构惩罚**，不能只按字符类别加分。
     * 不加惩罚就守不住：纯 ASCII 的 XML 被当作 UTF-16LE 解码时，
     * 每两个 ASCII 字节拼成一个 CJK 区汉字（`<?xm` → `㼼`），而汉字每字符 +3 分，
     * 于是这份**乱码**的得分 2.18 反而高于正确 UTF-8 解码的 1.00 ——
     * 结果整个 EPUB 的 container.xml / opf 被判成 UTF-16 解成乱码，
     * 书籍加载直接返回 null。
     *
     * 因此增加两项惩罚：
     *  - 文本几乎不含 ASCII（真实文本，哪怕是纯中文小说，也会带标点/数字/换行）；
     *  - 汉字集中在单一区段且没有任何常用标点（UTF-16 误读的典型形态）。
     */
    fun score(text: String): Double {
        if (text.isEmpty()) return Double.NEGATIVE_INFINITY
        var score = 0.0
        // 只看前 8K 字符就够判断了，大文件不必整本扫
        val limit = minOf(text.length, 8192)
        var asciiCount = 0
        var cjkCount = 0
        var punctCount = 0
        for (i in 0 until limit) {
            val c = text[i]
            when {
                c == '\uFFFD' -> score -= 12.0
                c == '\u0000' -> score -= 20.0
                c.code < 0x09 -> score -= 8.0
                c.code in 0x0E..0x1F -> score -= 8.0
                // 常用中文标点 / 汉字区间
                c.code in 0x4E00..0x9FFF -> {
                    score += 3.0
                    cjkCount++
                }
                c.code in 0x3000..0x303F -> {
                    score += 3.0
                    punctCount++
                }
                c.code in 0xFF00..0xFFEF -> {
                    score += 1.0
                    punctCount++
                }
                c.code in 0x20..0x7E -> {
                    score += 1.0
                    asciiCount++
                }
                c == '\n' || c == '\r' || c == '\t' -> {
                    score += 1.0
                    asciiCount++
                }
                else -> score += 0.2
            }
        }
        val average = score / limit
        // 真实文本（含纯中文小说）总有换行与少量 ASCII 标点；整段零 ASCII 几乎只可能是误读
        if (asciiCount == 0) {
            return average - 1.5
        }
        // UTF-16 误读会把 ASCII 成对拼成汉字：汉字占比极高且完全没有常用标点
        val cjkRatio = cjkCount.toDouble() / limit
        if (cjkRatio > 0.9 && punctCount == 0) {
            return average - 1.5
        }
        return average
    }

    private fun isUtf8Bom(head: ByteArray) = head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()

    /** BOM 识别（优先于一切猜测） */
    fun bomCharset(head: ByteArray): Charset? =
        when {
            isUtf8Bom(head) -> Charsets.UTF_8
            head.size >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            head.size >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            else -> null
        }

    fun bomLength(head: ByteArray): Int =
        when {
            isUtf8Bom(head) -> 3
            head.size >= 2 && (head[0] == 0xFF.toByte() || head[0] == 0xFE.toByte()) -> 2
            else -> 0
        }

    /**
     * 无 BOM 时的 UTF-16 猜测。
     *
     * 两条互补的判据：
     *
     * 1. **ASCII 的高字节为 0**：UTF-16LE 的 ASCII 字符低字节在前、高字节是 0，
     *    BE 则相反。中文正文里 ASCII 通常不少（数字、标点、英文），这个规律够可靠。
     * 2. **CJK 码点的低字节不像 ASCII**：纯中文的 UTF-16 里几乎全是汉字，
     *    码点低字节在 0x00..0xFF 分散分布，只有约 37% 落在 ASCII 可打印区。
     *    没有这条，纯中文 UTF-16 会被当成别的编码 —— 因为它几乎没有 ASCII。
     *
     * ### 为什么第 2 条要额外看「低字节」
     *
     * 直觉上会想用「高位字节落在汉字区 0x4E..0x9F」来认中文 ——
     * 但**ASCII 字母本身就在这个区间**（'A'..'Z' 是 0x41..0x5A，
     * 'a'..'z' 是 0x61..0x7A），所以「高位字节在汉字区」不能区分
     * 「真的中文 UTF-16」与「ASCII 文本被当成 UTF-16」。
     *
     * 低字节才能区分：
     * - ASCII 文本按 UTF-16 解 → 每个码点的低字节**必然**是可打印 ASCII（100%）；
     * - 中文 UTF-16 → 低字节分散在 0x00..0xFF，只有约 37% 落在 ASCII 可打印区。
     */
    private fun guessUtf16(
        bytes: ByteArray,
        limit: Int,
    ): Charset? {
        // LE 的 ASCII 是「低字节在前、高字节 0」，所以第二个字节（index+1）为 0 才说明是 LE；
        // BE 反过来，是第一个字节为 0。写反的话 UTF-16LE 会被判成 BE 导致整本乱码。
        var zeroAtHighByteOfLe = 0
        var zeroAtHighByteOfBe = 0
        // 码点落在 CJK 区的样本数
        var cjkCodePointOfLe = 0
        var cjkCodePointOfBe = 0
        // 码点落在「中文标点区」的样本数
        var punctCodePointOfLe = 0
        var punctCodePointOfBe = 0
        var samples = 0
        var i = 0
        while (i + 1 < limit && samples < 4096) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = bytes[i + 1].toInt() and 0xFF
            if (b1 == 0) zeroAtHighByteOfLe++
            if (b0 == 0) zeroAtHighByteOfBe++
            // LE：低字节在前 → 码点 = (b1 << 8) | b0
            val codePointLe = (b1 shl 8) or b0
            // BE：低字节在后 → 码点 = (b0 << 8) | b1
            val codePointBe = (b0 shl 8) or b1
            if (codePointLe in 0x4E00..0x9FFF) cjkCodePointOfLe++
            if (codePointBe in 0x4E00..0x9FFF) cjkCodePointOfBe++
            // 「中文标点」单独计数：中文正文里的句号、逗号、引号。
            //
            // 不能把汉字区与标点区合成一个大区间 ——
            // ASCII 两两组合落进 0x3000..0x9FFF 的概率（约 10%）远高于落进
            // 0x4E00..0x9FFF（约 0.6%），合并后 ASCII 误读也会「全是中文」。
            //
            // 标点区有三处：中文标点（0x3000..0x303F，如「」《》）、
            // 全角标点（0xFF00..0xFFEF，如 ，。！？）。
            if (codePointLe in 0x3000..0x303F || codePointLe in 0xFF00..0xFFEF) punctCodePointOfLe++
            if (codePointBe in 0x3000..0x303F || codePointBe in 0xFF00..0xFFEF) punctCodePointOfBe++
            i += 2
            samples++
        }
        if (samples == 0) return null
        // 「另一侧几乎为 0」用**乘法**表达，不用除法：
        // `samples / 20` 在 samples < 20 时是 0，条件退化成 `zero < 0` —— 恒假。
        // 那样短文件（< 40 字节）的 UTF-16 判定就完全只看一侧，
        // 与「另一侧不该有高字节 0」的意图不符。
        val otherSideThreshold = samples * 1 / 20
        // ### 区分「ASCII 文本」与「UTF-16 的中文」
        //
        // 这两者最难分：UTF-16 的中文每个字节都 < 0x80（汉字高位字节是 0x4E..0x9F），
        // 所以「纯 ASCII」这个判据对它无效。
        //
        // 区别在**码点落在哪**：
        // - ASCII 文本按 UTF-16 解 → 码点是两个 ASCII 字节拼成的数。
        //   ASCII 字符两两组合共 128×128 种：落在**汉字区**（0x4E00..0x9FFF）的
        //   不到 0.6%，落在**中文标点区**（0x3000..0x303F）的约 0.5%。
        // - 中文 UTF-16 → 码点绝大多数是汉字，另有若干真标点。
        //
        // 所以判据是**两条同时满足**：
        // 1. 汉字区码点占比 ≥ 50%（中文稳过，ASCII 误读 < 1%）；
        // 2. 标点区码点**至少有一个**（中文正文有标点；
        //    ASCII 误读出标点区码点的概率约 0.5%，几万个样本才碰上一次）。
        //
        // 第 2 条是必需的：没有它，「notes」误读成 BE 的 3 个码点
        // （`6E6F` `7465` `730A`）全在汉字区，会被当成 UTF-16 中文。
        val cjkRatioLe = cjkCodePointOfLe.toDouble() / samples
        val cjkRatioBe = cjkCodePointOfBe.toDouble() / samples
        val hasPunctLe = punctCodePointOfLe > 0
        val hasPunctBe = punctCodePointOfBe > 0
        if (cjkRatioLe >= CJK_RATIO_FOR_UTF16 && cjkRatioBe < CJK_RATIO_FOR_UTF16 && hasPunctLe) {
            return Charsets.UTF_16LE
        }
        if (cjkRatioBe >= CJK_RATIO_FOR_UTF16 && cjkRatioLe < CJK_RATIO_FOR_UTF16 && hasPunctBe) {
            return Charsets.UTF_16BE
        }
        return when {
            // ASCII 高字节为 0 的典型形态
            zeroAtHighByteOfLe > samples * 3 / 10 && zeroAtHighByteOfBe <= otherSideThreshold -> Charsets.UTF_16LE
            zeroAtHighByteOfBe > samples * 3 / 10 && zeroAtHighByteOfLe <= otherSideThreshold -> Charsets.UTF_16BE
            else -> null
        }
    }

    /**
     * 是不是**纯 ASCII**（每个字节都 < 0x80）。
     *
     * ### 为什么纯 ASCII 要单独短路
     *
     * 纯 ASCII 字节按 UTF-16BE 解码时，每两个字节会拼成一个 CJK 区汉字
     * （`He` → `䡥`），而汉字每个 +3 分、ASCII 每个 +1 分 ——
     * 误读的得分反而更高，于是整本 ASCII 文件被解成乱码。
     *
     * 实测 17 个 ASCII 样本里 11 个中招，且**能否躲过取决于长度奇偶**：
     * `Lorem ipsum dolor sit amet\n`（27 字节）侥幸躲过，
     * `Hello world\n`（12 字节）却中招 —— 用户完全无法预测。
     *
     * 而纯 ASCII 文本本来就该按单字节编码解：UTF-8 与 ASCII 完全一致，
     * GB18030 也解得对。**不需要猜**。
     */
    private fun isPureAscii(
        bytes: ByteArray,
        limit: Int,
    ): Boolean {
        val end = minOf(limit, bytes.size)
        for (i in 0 until end) {
            if (bytes[i].toInt() and 0xFF >= 0x80) return false
        }
        return true
    }

    /**
     * UTF-8 扫描的结果：合法与非法序列的分布。
     *
     * ### 为什么合法 UTF-8 应当直接采用
     *
     * GB18030 能解 UTF-8 字节恰恰说明**它不是 GB18030**（GBK 只占双字节区，
     * UTF-8 的多字节序列在 GBK 里是无效组合）。所以「GB18030 也解得出」不能作为
     * 「这是 GB18030」的证据。
     *
     * 实际后果：一个 UTF-8 中文 txt 里混进**一个**坏字节（下载中断、
     * GBK/UTF-8 混排、编辑器转换残留），UTF-8 解码会产生 U+FFFD（扣 12 分），
     * 而 GB18030 把同一串字节解成「看起来像中文」的错字（汉字 +3 分）——
     * 分数更高，**整本**（不是那一行）被切成 GB18030 乱码。
     *
     * 所以：坏字节比例低时直接按 UTF-8 解，不再让 GB18030 参与竞争。
     * 用比例而不是「有没有」：少数坏字节只该影响局部，
     * 绝大多数字节仍能正常解码 —— 那时按 UTF-8 解（带少量 U+FFFD）
     * 远好于整本翻成 GB18030 乱码。
     */
    private data class Utf8Scan(
        val invalidCount: Int,
        val totalCount: Int,
        val validBytes: Int,
        val totalBytes: Int,
    ) {
        val ratio: Double get() = if (totalCount == 0) 0.0 else invalidCount.toDouble() / totalCount

        /**
         * 合法字节占总字节的比例。
         *
         * 这是判断「整体是不是 UTF-8」的关键指标：
         * 一个坏字节最多影响 4 个字节，占比几乎不变；
         * 而 UTF-16 中文/GBK 的字节在 UTF-8 下几乎全不合法，占比极低。
         */
        val validByteRatio: Double get() = if (totalBytes == 0) 0.0 else validBytes.toDouble() / totalBytes
    }

    /**
     * 扫一遍字节，算出 UTF-8 的合法/非法情况。
     *
     * 只数**序列**级别的非法：一个坏的首字节，或一个缺续字节的多字节序列。
     * 续字节本身（0x80..0xBF）出现在首字节位置也算非法。
     */
    private fun scanUtf8(
        bytes: ByteArray,
        limit: Int,
    ): Utf8Scan {
        val end = minOf(limit, bytes.size)
        if (end == 0) return Utf8Scan(0, 0, 0, 0)
        var invalid = 0
        var total = 0
        var validBytes = 0
        var i = 0
        while (i < end) {
            val b = bytes[i].toInt() and 0xFF
            val following =
                when {
                    b < 0x80 -> 0
                    b in 0xC2..0xDF -> 1
                    b in 0xE0..0xEF -> 2
                    b in 0xF0..0xF4 -> 3
                    // 0x80..0xBF 是续字节，不能出现在首字节位置
                    // 0xC0/0xC1 是过长编码，0xF5..0xFF 超出 Unicode 范围
                    else -> -1
                }
            if (following < 0) {
                invalid++
                total++
                i++
                continue
            }
            if (i + following >= end) {
                // 末尾被截断的多字节序列：算一个坏字节
                if (following > 0) {
                    invalid++
                    total++
                }
                break
            }
            var bad = false
            for (k in 1..following) {
                val cont = bytes[i + k].toInt() and 0xFF
                if (cont !in 0x80..0xBF) {
                    bad = true
                    break
                }
            }
            total++
            if (bad) {
                invalid++
            } else {
                validBytes += following + 1
            }
            i += following + 1
        }
        return Utf8Scan(invalid, total, validBytes, end)
    }

    /**
     * 候选编码。
     *
     * GB18030 是 GBK 的超集，试它即可覆盖 GBK / GB2312。
     *
     * 必须**同时**列出 UTF-16LE/BE：无 BOM 的纯中文 UTF-16 里几乎没有 ASCII，
     * [guessUtf16] 的「高字节为 0」判据失效；而 UTF-8 解出来是一堆 U+FFFD、
     * GB18030 却能解出一串「看起来像中文」的错字，评分反而更高 ——
     * 纯中文、无英文数字的 UTF-16LE 字节会被它解得面目全非。
     * 纳入两种 UTF-16 后，正确编码解出的零散控制字符更少，会自然胜出。
     */
    private val candidates: List<Charset?> =
        listOf(
            Charsets.UTF_8,
            runCatching { Charset.forName("GB18030") }.getOrNull(),
            Charsets.UTF_16LE,
            Charsets.UTF_16BE,
        )

    /** 解码一段字节（自动识别编码） */
    fun decode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        bomCharset(bytes)?.let { bom ->
            val skip = bomLength(bytes)
            return runCatching { String(bytes, skip, bytes.size - skip, bom) }.getOrDefault("")
        }
        // ### UTF-16 先看字节模式
        //
        // 顺序很重要：UTF-16 的 ASCII 文本每个字符占 2 字节（`C` → `43 00`），
        // **每个字节都 < 0x80**，所以「纯 ASCII」的判断不能放在它前面 ——
        // 否则 UTF-16 的 ASCII 文本会被当成单字节编码解成乱码。
        guessUtf16(bytes, bytes.size)?.let { cs ->
            return runCatching { String(bytes, cs) }.getOrDefault("")
        }
        // ### 纯 ASCII：不需要猜
        //
        // 过了 UTF-16 那一关之后，字节里没有 0x00（UTF-16 的高字节必然是 0），
        // 全是 < 0x80 —— 这就是单字节编码，UTF-8 与 ASCII 完全一致。
        //
        // 为什么必须短路：纯 ASCII 按 UTF-16 解会拼出 CJK 汉字，评分反而更高
        // （汉字 +3 / ASCII +1），于是整本 ASCII 文件被解成乱码。
        // 实测 17 个样本里 11 个中招，且能否躲过取决于长度奇偶。
        if (isPureAscii(bytes, bytes.size)) {
            return String(bytes, Charsets.UTF_8)
        }
        // ### 大体是 UTF-8 时也按 UTF-8 解
        //
        // 少数坏字节只该影响**局部**（那几个字符变成 U+FFFD），
        // 而不是让整本翻成 GB18030 乱码。
        //
        // 判据是「合法 UTF-8 序列的**字节**占比够高」：
        // 一个坏字节只影响它自己那一个序列（1~4 字节），
        // 而整本 GB18030 或 UTF-16 中文在 UTF-8 下几乎全是非法序列。
        //
        // 只看「序列个数」不够：UTF-16 中文里每个汉字的高位字节
        // 恰好是合法首字节（0x4E..0x9F 部分落在 0xC2..0xDF 之外，
        // 但 0xE0..0xEF 落在范围内），序列数看着不少，字节占比却极低。
        val scan = scanUtf8(bytes, bytes.size)
        if (scan.validByteRatio >= MIN_UTF8_VALID_BYTE_RATIO) {
            return runCatching { String(bytes, Charsets.UTF_8) }.getOrDefault("")
        }
        // ### 竞争：但偏好「少量替换字符」而不是「整本错字」
        //
        // 走到这里说明 UTF-8 有相当比例的非法字节 —— 可能是真的 GB18030，
        // 也可能是 UTF-8 里混进了不少坏字节。
        //
        // 这两种情况在**分数**上分不开：GB18030 把坏字节解成「看起来像中文」的
        // 错字（+3 分），UTF-8 把坏字节解成 U+FFFD（-12 分）——
        // 分数上 GB18030 赢，但**用户体验**上 UTF-8 赢：
        // 少量 U+FFFD 只影响几个字，GB18030 错字影响的是整本。
        //
        // 所以先比「替换字符占输出的比例」：比例小的那个赢。
        var best = ""
        var bestScore = Double.NEGATIVE_INFINITY
        var bestReplacementRatio = Double.MAX_VALUE
        for (cs in candidates) {
            if (cs == null) continue
            val text = runCatching { String(bytes, cs) }.getOrNull() ?: continue
            if (text.isEmpty()) continue
            val replacementRatio = text.count { it == REPLACEMENT_CHAR }.toDouble() / text.length
            val s = score(text)
            val better =
                when {
                    replacementRatio < bestReplacementRatio -> true
                    // 替换比例相同（都很干净或都很脏）时再比分数
                    replacementRatio == bestReplacementRatio -> s > bestScore
                    else -> false
                }
            if (better) {
                bestScore = s
                bestReplacementRatio = replacementRatio
                best = text
            }
        }
        return best
    }

    /** 只读文件开头一小段判断编码，再整本按该编码解码（避免整本试错两遍） */
    fun detectCharset(
        file: File,
        sampleBytes: Int = 64 * 1024,
    ): Charset {
        val size = minOf(file.length(), sampleBytes.toLong()).toInt().coerceAtLeast(1)
        val head = ByteArray(size)
        runCatching { file.inputStream().use { it.read(head) } }
        bomCharset(head)?.let { return it }
        // 顺序与 [decode] 一致：UTF-16 的 ASCII 文本每个字节都 < 0x80，
        // 必须在「纯 ASCII」判断**之前**处理。
        guessUtf16(head, head.size)?.let { return it }
        if (isPureAscii(head, head.size)) return Charsets.UTF_8
        // 坏字节比例低时也按 UTF-8：见 [decode] 里的理由。
        if (scanUtf8(head, head.size).validByteRatio >= MIN_UTF8_VALID_BYTE_RATIO) return Charsets.UTF_8
        var best: Charset = Charsets.UTF_8
        var bestScore = Double.NEGATIVE_INFINITY
        var bestReplacementRatio = Double.MAX_VALUE
        for (cs in candidates) {
            if (cs == null) continue
            val text = runCatching { String(head, cs) }.getOrNull() ?: continue
            if (text.isEmpty()) continue
            val replacementRatio = text.count { it == REPLACEMENT_CHAR }.toDouble() / text.length
            val s = score(text)
            // 替换比例小者优先；相同时再比分数。理由见 [decode]。
            val better =
                when {
                    replacementRatio < bestReplacementRatio -> true
                    replacementRatio == bestReplacementRatio -> s > bestScore
                    else -> false
                }
            if (better) {
                bestScore = s
                bestReplacementRatio = replacementRatio
                best = cs
            }
        }
        return best
    }
}
