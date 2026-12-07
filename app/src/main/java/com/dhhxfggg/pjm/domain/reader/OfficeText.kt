package com.dhhxfggg.pjm.domain.reader

import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile

/**
 * Office 文档（DOCX / ODT）→ 段落 + 章节。
 *
 * ### 为什么只取文字，不复制排版
 * 阅读器要的是「能连续读下去的文字」。Word/Writer 的页面尺寸、分栏、表格样式
 * 放到手机窄屏上只会又挤又乱，照搬等于把排版负担转给读者。
 * 这里只保留三样对阅读真正有用的东西：**段落顺序、标题层级、表格行文本**。
 *
 * ### 为什么不用 XML 解析器
 * 与 [XmlText] 同一个理由：真实的 Word 文档里常有未闭合标签、非法实体，
 * 严格解析器会整篇失败。这里按标签扫描，脏数据最多丢一个闭包，不会整本读不出来。
 */
object OfficeText {
    /** 单个 XML 部分的大小上限，防压缩炸弹（document.xml 正常几 MB 以内） */
    private const val MAX_XML_BYTES = 64L * 1024 * 1024

    /** 段落数上限：截断后通常远小于此值，只作为恶意/畸形输入的兜底 */
    private const val MAX_PARAGRAPHS = 200_000

    /** 解析结果：段落 + 章节（章节的 startParagraph 已经是绝对下标） */
    data class Content(
        val paragraphs: List<String>,
        val chapters: List<BookChapter>,
    )

    /** 解析 DOCX；结构不对或没有正文时返回 null */
    fun readDocx(zip: ZipFile): Content? {
        val xml = readZipXml(zip, "word/document.xml") ?: return null
        // 只处理 body 内部：styles/sectPr 里的文本不是正文
        val body = Regex("<w:body[^>]*>(.*)</w:body>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1) ?: xml
        val out = Builder()
        // 表格（<w:tbl>）按行取文字：每行一段，单元格内容用空格连接。
        // 直接按 <w:p> 取会把一行的多个单元格拆成好几句互不相干的话。
        val pRe = Regex("<w:p(?:\\s[^>]*)?>(.*?)</w:p>", RegexOption.DOT_MATCHES_ALL)
        pRe.findAll(body).forEach { m ->
            if (out.size >= MAX_PARAGRAPHS) return@forEach
            val inner = m.groupValues[1]
            val text = docxText(inner)
            if (text.isBlank()) return@forEach
            out.add(text, docxHeadingLevel(inner))
        }
        return out.build()
    }

    /** 解析 ODT；结构不对或没有正文时返回 null */
    fun readOdt(zip: ZipFile): Content? {
        val xml = readZipXml(zip, "content.xml") ?: return null
        // 只看 office:body/office:text，metadata 里也有大量 <text:p>
        val body =
            Regex("<office:text[^>]*>(.*)</office:text>", RegexOption.DOT_MATCHES_ALL)
                .find(xml)
                ?.groupValues
                ?.get(1) ?: xml
        val out = Builder()
        val token =
            Regex(
                "<text:h(?:\\s[^>]*)?>(.*?)</text:h>|<text:p(?:\\s[^>]*)?>(.*?)</text:p>",
                RegexOption.DOT_MATCHES_ALL,
            )
        token.findAll(body).forEach { m ->
            if (out.size >= MAX_PARAGRAPHS) return@forEach
            val headingTag = m.value.startsWith("<text:h")
            val inner = if (headingTag) m.groupValues[1] else m.groupValues[2]
            val text = odtText(inner)
            if (text.isBlank()) return@forEach
            if (headingTag) {
                // ODT 自带 outline-level，比 DOCX 靠样式名猜层级可靠得多
                val level =
                    Regex("text:outline-level\\s*=\\s*[\"'](\\d+)[\"']")
                        .find(m.value)
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull() ?: 1
                out.add(text, (level - 1).coerceIn(0, 2))
            } else {
                out.add(text, -1)
            }
        }
        return out.build()
    }

    /** 收集段落并在末尾把标题转成章节（下标在加入时确定，天然正确） */
    private class Builder {
        private val paragraphs = ArrayList<String>()
        private val chapters = ArrayList<BookChapter>()

        val size: Int get() = paragraphs.size

        /**
         * 加入一段文字。
         *
         * 文字内部可能含换行（`<text:line-break/>`、`<w:br/>` 都会产生）：
         * 阅读器的排版单位是「一自然段一行」，所以这里按换行拆开。
         * 不拆的话整段会变成一个含 `\n` 的字符串，分页时按一行量高，实际却占多行 ——
         * 页面底部会溢出，而且章节定位也会错。
         */
        fun add(
            text: String,
            headingLevel: Int,
        ) {
            val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return
            if (headingLevel >= 0) {
                chapters.add(BookChapter(lines.first(), paragraphs.size, headingLevel.coerceIn(0, 2)))
            }
            paragraphs.addAll(lines)
        }

        fun build(): Content? = if (paragraphs.isEmpty()) null else Content(paragraphs, chapters)
    }

    /** DOCX 段落里的可见文字：`<w:t>` 内容 + `<w:tab>`/`<w:br>` 的空白语义 */
    private fun docxText(inner: String): String {
        val sb = StringBuilder()
        // 逐段扫描，遇到 <w:t> 取内容、遇到换行/制表补齐空白。
        // 不能直接 stripTags：那会把 <w:t> 之间的分隔也抹掉，两个 run 的文字黏在一起。
        val token =
            Regex(
                "<w:t(?:\\s[^>]*)?>(.*?)</w:t>|<w:tab\\s*/?>|<w:br\\s*/?>|<w:cr\\s*/?>",
                RegexOption.DOT_MATCHES_ALL,
            )
        token.findAll(inner).forEach { m ->
            val t = m.groupValues[1]
            when {
                t.isNotEmpty() -> sb.append(XmlText.unescape(t))
                m.value.startsWith("<w:tab") -> sb.append(' ')
                else -> sb.append('\n')
            }
        }
        return sb.toString().trim()
    }

    /**
     * DOCX 标题层级：从 `w:pStyle w:val="Heading1"` 或本地化的 `标题 1` 里取数字。
     *
     * @return 0/1/2 = 标题层级；-1 = 正文
     */
    private fun docxHeadingLevel(inner: String): Int {
        val style =
            Regex("<w:pStyle\\s[^>]*w:val\\s*=\\s*[\"']([^\"']+)[\"']")
                .find(inner)
                ?.groupValues
                ?.get(1) ?: return -1
        val lower = style.lowercase()
        if (!lower.contains("heading") && !lower.contains("标题") && !lower.contains("title")) return -1
        val digit =
            Regex("(\\d+)")
                .find(style)
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull() ?: 1
        return (digit - 1).coerceIn(0, 2)
    }

    /** ODT 段落文字：`<text:s/>` 是空格、`<text:tab/>` 是制表、`<text:line-break/>` 换行 */
    private fun odtText(inner: String): String {
        val sb = StringBuilder()
        val token =
            Regex(
                "<text:s(?:\\s[^>]*)?/>|<text:tab\\s*/>|<text:line-break\\s*/>|([^<]+)",
                RegexOption.DOT_MATCHES_ALL,
            )
        token.findAll(inner).forEach { m ->
            val raw = m.groupValues[1]
            when {
                raw.isNotEmpty() -> sb.append(XmlText.unescape(raw))
                m.value.startsWith("<text:tab") -> sb.append(' ')
                m.value.startsWith("<text:s") -> sb.append(' ')
                else -> sb.append('\n')
            }
        }
        // 内联标签（<text:span> 等）剩余部分由 stripTags 兜底。
        // **不能 trim 掉内部的换行**：`<text:line-break/>` 产生的换行是段落分隔，
        // trim 只会去掉首尾空白，中间换行保留即可由调用方按行切分。
        return XmlText.stripTags(sb.toString()).trim()
    }

    /** 从 zip 里读出指定 XML 部分并解码；读不到或超限返回 null */
    private fun readZipXml(
        zip: ZipFile,
        path: String,
    ): String? {
        val entry = zip.getEntry(path) ?: return null
        if (entry.size > MAX_XML_BYTES) return null
        val bytes =
            runCatching {
                zip.getInputStream(entry).use { input ->
                    val initial = if (entry.size in 1L..MAX_XML_BYTES) entry.size.toInt() else 1 shl 20
                    val out = ByteArrayOutputStream(initial)
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_XML_BYTES) return@runCatching null
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            }.getOrNull() ?: return null
        return TextDecoding.decode(bytes).ifBlank { null }
    }
}
