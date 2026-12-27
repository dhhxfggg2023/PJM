package com.dhhxfggg.pjm.domain.reader

/**
 * RTF → 段落。
 *
 * ### 只实现阅读需要的部分
 * RTF 是「纯文本里嵌控制字」的格式。读小说只需要：分段（`\par`）、
 * 代码页（`\ansicpg936`）、Unicode 转义（`\uN?`）、以及跳过不认识的组。
 * 表格、图片、域代码、样式表一律不进正文 —— 它们对连续阅读没有帮助。
 *
 * ### 关键坑：中文 RTF 的编码
 * 中文 RTF 有两种写法：`\ansicpg936`（GBK）+ 原始双字节，或 `\uN?` 转义。
 * 因此**不能**先按 UTF-8 把整篇转成 String 再解析：代码页声明在文件头，
 * 必须先按字节扫描、边扫边按当前声明的代码页解码。
 */
object RtfText {
    /** 段落数上限，防病态输入把内存撑爆 */
    private const val MAX_PARAGRAPHS = 200_000

    /** 每个段落都要压缩空白，正则只编译一次 */
    private val WS = Regex("[ \\t\\u00A0]+")

    /**
     * 解析 RTF 字节为段落。
     *
     * @param bytes 原始字节（不要先经过 TextDecoding：代码页在 RTF 内部声明）
     * @return 段落列表；不是 RTF 或没有正文时返回空列表
     */
    fun toParagraphs(bytes: ByteArray): List<String> {
        if (bytes.isEmpty()) return emptyList()
        return Parser(bytes).parse()
    }

    private class Parser(
        private val data: ByteArray,
    ) {
        private var pos = 0

        /** 当前代码页；中文 RTF 遇到 `\ansicpg936` 后换成 GB18030 */
        private var charset: java.nio.charset.Charset = Charsets.UTF_8

        private val paragraphs = ArrayList<String>()
        private val line = StringBuilder()

        /** 待解码的多字节缓冲：高位字节攒在一起，按当前代码页一次性解码 */
        private val pending = ArrayList<Byte>()

        /** 组深度与「从该深度起整组跳过」的标记（-1 = 不跳过） */
        private var depth = 0
        private var skipDepth = -1

        fun parse(): List<String> {
            while (pos < data.size && paragraphs.size < MAX_PARAGRAPHS) {
                val b = data[pos].toInt() and 0xFF
                when {
                    b == '{'.code -> {
                        depth++
                        pos++
                    }
                    b == '}'.code -> {
                        // 退出跳过组：回到父层就恢复
                        if (skipDepth >= 0 && depth <= skipDepth) skipDepth = -1
                        depth--
                        pos++
                    }
                    b == '\\'.code -> readControl()
                    else -> readTextByte(b)
                }
            }
            flushParagraph()
            return paragraphs
        }

        private fun readControl() {
            pos++ // 跳过反斜杠
            if (pos >= data.size) return
            val c = data[pos].toInt().toChar()

            // 非字母：转义符号或单字节十六进制
            if (!c.isLetter()) {
                when (c) {
                    '\'' -> readHexByte()
                    '\\', '{', '}' -> {
                        if (skipDepth < 0) {
                            flushPending()
                            line.append(c)
                        }
                        pos++
                    }
                    '*' -> {
                        // \* 后面跟的是一个「不认识就忽略」的可选目标组，整组跳过
                        if (skipDepth < 0) skipDepth = depth
                        pos++
                    }
                    '~' -> {
                        if (skipDepth < 0) flushAndAppend('\u00A0')
                        pos++
                    }
                    '-', '_' -> {
                        if (skipDepth < 0) flushAndAppend('-')
                        pos++
                    }
                    '\n', '\r' -> {
                        if (skipDepth < 0) appendNewline()
                        pos++
                    }
                    else -> pos++
                }
                return
            }

            // 控制字：字母序列 + 可选数字参数
            val start = pos
            while (pos < data.size && data[pos].toInt().toChar().isLetter()) pos++
            val word = String(data, start, pos - start, Charsets.US_ASCII)
            var sign = 1
            if (pos < data.size && data[pos].toInt().toChar() == '-') {
                sign = -1
                pos++
            }
            var num = -1
            var hasNum = false
            var value = 0
            while (pos < data.size && data[pos].toInt().toChar().isDigit()) {
                hasNum = true
                value = value * 10 + (data[pos].toInt() - '0'.code)
                pos++
            }
            if (hasNum) num = value * sign
            // 控制字后面的单个空格是分隔符，不属于内容
            if (pos < data.size && data[pos].toInt() == ' '.code) pos++

            // 代码页与字体表必须在跳过判断**之前**处理：
            // 它们本身就常出现在 {\fonttbl ...} 这类组里，先跳过就永远读不到。
            when (word) {
                "ansicpg" -> {
                    if (hasNum) charset = codepageCharset(num)
                    return
                }
                "uc" -> return // \ucN 指定 \u 后跟几个替代字符，简化处理按固定 1 个
                "f", "fcharset" -> return
            }
            if (skipDepth >= 0) return

            when (word) {
                "par", "line", "sect" -> appendNewline()
                "tab" -> flushAndAppend('\t')
                "u" -> readUnicodeEscaped(num)
                // 这些组里的内容不是正文：整组跳过
                "pict", "object", "fonttbl", "colortbl", "stylesheet", "info", "listtable", "listoverridetable" ->
                    if (skipDepth < 0) skipDepth = depth
                else -> Unit
            }
        }

        /**
         * `\uN?`：N 是码点（负数表示 > 32767 的部分），后面跟一个替代字符要跳过。
         */
        private fun readUnicodeEscaped(num: Int) {
            val cp = if (num < 0) num + 65536 else num
            if (cp in 0..0x10FFFF) {
                runCatching {
                    flushPending()
                    line.append(String(Character.toChars(cp)))
                }
            }
            // 跳过替代字符（通常是 '?'）：不能把 { } \ 当成替代字符
            if (pos < data.size) {
                val next = data[pos].toInt() and 0xFF
                if (next != '{'.code && next != '}'.code && next != '\\'.code) pos++
            }
        }

        /** `\'hh`：单字节十六进制，中文 RTF 的 GBK 双字节就是两个这种 */
        private fun readHexByte() {
            pos++ // 跳过 '
            if (pos + 1 >= data.size) return
            val hi = hex(data[pos].toInt().toChar())
            val lo = hex(data[pos + 1].toInt().toChar())
            pos += 2
            if (hi < 0 || lo < 0) return
            if (skipDepth >= 0) return
            pending.add(((hi * 16 + lo) and 0xFF).toByte())
        }

        private fun readTextByte(b: Int) {
            pos++
            if (skipDepth >= 0) return
            when {
                // ASCII 快路径：先冲掉挂起的多字节，再直接追加
                b in 0x20..0x7E -> flushAndAppend(b.toChar())
                b == 0x09 -> flushAndAppend('\t')
                // RTF 里裸 CR/LF 不是内容
                b == 0x0D || b == 0x0A -> Unit
                else -> pending.add(b.toByte())
            }
        }

        private fun flushAndAppend(c: Char) {
            flushPending()
            line.append(c)
        }

        private fun flushPending() {
            if (pending.isEmpty()) return
            val bytes = pending.toByteArray()
            pending.clear()
            line.append(runCatching { String(bytes, charset) }.getOrDefault(""))
        }

        private fun appendNewline() {
            flushPending()
            flushParagraph()
        }

        private fun flushParagraph() {
            val text = line.toString().replace(WS, " ").trim()
            line.clear()
            if (text.isNotEmpty() && paragraphs.size < MAX_PARAGRAPHS) paragraphs.add(text)
        }

        private fun hex(c: Char): Int =
            when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> -1
            }

        private fun codepageCharset(cp: Int): java.nio.charset.Charset =
            when (cp) {
                // 936 用 GB18030 而不是 GBK：它是超集，能多认一些生僻字
                936 -> charsetOr("GB18030")
                950 -> charsetOr("Big5")
                932 -> charsetOr("Shift_JIS")
                949 -> charsetOr("EUC-KR")
                1250, 1251, 1252, 1253, 1254, 1255, 1256, 1257, 1258 -> charsetOr("windows-$cp")
                65001 -> Charsets.UTF_8
                else -> Charsets.UTF_8
            }

        private fun charsetOr(name: String): java.nio.charset.Charset = charsetOrNull(name) ?: Charsets.UTF_8

        private fun charsetOrNull(name: String): java.nio.charset.Charset? =
            try {
                java.nio.charset.Charset
                    .forName(name)
            } catch (_: Exception) {
                null
            }
    }
}
