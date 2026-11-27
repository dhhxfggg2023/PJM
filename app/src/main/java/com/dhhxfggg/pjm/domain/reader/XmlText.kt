package com.dhhxfggg.pjm.domain.reader

/**
 * 轻量 XHTML/XML 辅助：只做阅读器需要的那几件事。
 *
 * 不引入 XML 解析器的原因：电子书里的 XHTML 经常不是合法 XML（未闭合的 br/img、
 * 裸的 & 符号），严格解析器会整本解析失败；这里的正则/手写扫描对脏数据更宽容。
 */
object XmlText {
    /**
     * 标签匹配：**必须以标签名开头**（字母、斜杠+字母、感叹号、问号）。
     *
     * 旧写法是 `<[^>]+>`，而 [^>] 包含换行，于是正文里只要出现一个裸 `<`
     *（数学式 `a < b`、代码片段、脏 XHTML），就会一路吞到下一个 `>` 甚至文件末尾：
     * 实测 `<p>MATH: a < b and c > d</p>` 被剥成 `MATH: a  d` —— 中间正文凭空消失，
     * 而加载路径不做任何「内容变短」校验，读者只会觉得「这本书少了一半」。
     *
     * 新规则要求 `<` 之后紧跟标签名才当作标签，`a < b` 里的 `< b` 不匹配，正文得以保留。
     */
    private val TAG = Regex("</?[A-Za-z][A-Za-z0-9:-]*(\\s[^<>]*)?/?>|<![^<>]*>|<\\?[^<>]*\\?>")
    private val SCRIPT_STYLE = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
    private val BR = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val BLOCK_CLOSE = Regex("</(p|div|h[1-6]|li|tr|section|article|blockquote|pre)>", RegexOption.IGNORE_CASE)
    private val LI_OPEN = Regex("<li[^>]*>", RegexOption.IGNORE_CASE)
    private val WS = Regex("[ \\t\\u00A0]+")
    private val BLANK_LINES = Regex("\\n{3,}")
    private val NUM_ENTITY = Regex("&#(\\d+);")
    private val HEX_ENTITY = Regex("&#[xX]([0-9a-fA-F]+);")

    data class OpfMetadata(
        val title: String? = null,
        val author: String? = null,
    )

    fun tags(
        xml: String,
        name: String,
    ): List<String> = Regex("<$name\\s[^>]*>", RegexOption.IGNORE_CASE).findAll(xml).map { it.value }.toList()

    /** 取标签文本（含嵌套），如 dc:title */
    fun firstTagText(
        xml: String,
        name: String,
    ): String? =
        Regex("<$name[^>]*>(.*?)</$name>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(xml)
            ?.groupValues
            ?.get(1)
            ?.let { stripTags(it).trim() }
            ?.ifBlank { null }

    fun parseOpfMetadata(opf: String): OpfMetadata {
        val title = firstTagText(opf, "dc:title") ?: firstTagText(opf, "title")
        val creator = firstTagText(opf, "dc:creator") ?: firstTagText(opf, "creator")
        return OpfMetadata(title, creator)
    }

    /** 从标签文本里取属性值：手写查找，避免正则引号把 Kotlin 字符串写坏 */
    fun attr(
        tag: String,
        name: String,
    ): String? {
        var i = 0
        while (true) {
            val idx = tag.indexOf(name, i, ignoreCase = true)
            if (idx < 0) return null
            // 裸子串匹配会命中属性值里的同名文本；真正的属性名前面必须是空白
            if (idx > 0 && tag[idx - 1].isWhitespace()) {
                var v = idx + name.length
                while (v < tag.length && tag[v].isWhitespace()) v++
                if (v < tag.length && tag[v] == '=') {
                    v++
                    while (v < tag.length && tag[v].isWhitespace()) v++
                    val quote = if (v < tag.length) tag[v] else ' '
                    if (v < tag.length && (quote == '"' || quote == '\'')) {
                        val end = tag.indexOf(quote, v + 1)
                        if (end > v) return tag.substring(v + 1, end)
                    } else {
                        var end = v
                        while (end < tag.length && !tag[end].isWhitespace() && tag[end] != '>') end++
                        if (end > v) return tag.substring(v, end)
                    }
                }
            }
            i = idx + name.length
        }
    }

    /**
     * 相对路径拼接并归一化 `.` / `..`。
     *
     * EPUB 的 OPF 常在子目录（OEBPS/content.opf），manifest href 用 `../Text/ch1.xhtml`，
     * 简单拼接得到 OEBPS/../Text/ch1.xhtml，与 ZIP 里的 Text/ch1.xhtml 精确匹配必然失败，
     * 导致章节/封面/nav 全部定位不到。
     */
    fun join(
        base: String,
        href: String,
    ): String {
        val clean = href.substringBefore('#').replace('\\', '/')
        val full = if (base.isEmpty() || clean.startsWith("/")) clean else base.trimEnd('/') + "/" + clean
        val parts = ArrayDeque<String>()
        for (seg in full.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(seg)
            }
        }
        return parts.joinToString("/")
    }

    fun stripTags(s: String): String = s.replace(TAG, "")

    /**
     * HTML/XHTML → 段落列表。
     * 块级标签结束处断行，空行丢弃，实体还原，连续空白压成一个空格。
     */
    fun toParagraphs(html: String): List<String> {
        var s = html.replace(SCRIPT_STYLE, " ")
        // 块级标签结束必须替换成真正换行符。之前写的是字面量 "\\n"（反斜杠+n），
        // 于是每段尾部多出两个可见字符，且 HtmlText.headings 的「纯文本 == 标题」精确匹配恒失败。
        s = s.replace(BR, "\n")
        s = s.replace(BLOCK_CLOSE, "\n")
        s = s.replace(LI_OPEN, "· ")
        s = stripTags(s)
        s = unescape(s)
        s = s.replace(WS, " ")
        s = s.replace(BLANK_LINES, "\n\n")
        return s
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    fun unescape(s: String): String =
        s
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&ldquo;", "\u201C")
            .replace("&rdquo;", "\u201D")
            .replace("&lsquo;", "\u2018")
            .replace("&rsquo;", "\u2019")
            .replace("&amp;", "&")
            .replace(HEX_ENTITY) { m ->
                m.groupValues[1].toIntOrNull(16)?.let { runCatching { String(Character.toChars(it)) }.getOrNull() } ?: m.value
            }.replace(NUM_ENTITY) { m ->
                m.groupValues[1].toIntOrNull()?.let { runCatching { String(Character.toChars(it)) }.getOrNull() } ?: m.value
            }
}
