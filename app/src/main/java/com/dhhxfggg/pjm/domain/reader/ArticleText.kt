package com.dhhxfggg.pjm.domain.reader

/**
 * 网页正文抽取：把 HTML 变成「可以直接入库的纯文本」。
 *
 * ### 为什么不用阅读器那一套直接上
 * `XmlText.toParagraphs` 会忠实地把**整页**的文字都留下来 —— 对设备里的
 * 电子书正好（那是排版好的正文），对网页则是灾难：导航、侧栏、页脚、
 * "相关推荐"全都会被检索到，用户问「这篇文章讲了什么」时命中的是页脚版权声明。
 *
 * 所以这里先做三件网页独有的事，再交给 `XmlText` 转段落：
 *  1. 丢掉脚本/样式/导航/页眉页脚/表单这类**不可能属于正文**的块；
 *  2. 有 `<article>` / `<main>` 且它确实占了全页正文的大头时，只取它；
 *  3. 用 `<title>` 作为资料标题（用户一眼能认出是哪篇文章）。
 *
 * ### 做不到的部分，说清楚
 * 靠 JS 渲染出来的内容、需要登录才能看的内容，这里都拿不到 ——
 * 抓下来是什么样就存什么样，不假装抓全了。真正的浏览器渲染要 WebView，
 * 那是另一个量级的复杂度和风险（页面脚本能做的事远超「取一段文字」）。
 */
object ArticleText {
    /** 抽出来的结果：标题可能没有（不是每个页面都写 `<title>`） */
    data class Extracted(
        val title: String?,
        val text: String,
    )

    /** 这些块里的文字一律不要：脚本与样式是代码，导航/页脚/表单是页面壳 */
    private val DROP_BLOCKS =
        Regex(
            "(?is)<(script|style|noscript|svg|iframe|nav|header|footer|aside|form|button)\\b[^>]*>.*?</\\1\\s*>",
        )

    private val MAIN_BLOCKS = Regex("(?is)<(article|main)\\b[^>]*>(.*?)</\\1\\s*>")

    private val TITLE_TAG = Regex("(?is)<title[^>]*>(.*?)</title\\s*>")

    private val WS = Regex("[ \\t\\u00A0]+")

    fun extract(html: String): Extracted {
        val title =
            TITLE_TAG
                .find(html)
                ?.groupValues
                ?.get(1)
                ?.let { XmlText.unescape(XmlText.stripTags(it)) }
                ?.replace(WS, " ")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        val cleaned = DROP_BLOCKS.replace(html, " ")
        val whole = XmlText.toParagraphs(cleaned)
        if (whole.isEmpty()) return Extracted(title, "")

        // 只有「正文块自己就占了全页一半以上的文字」时才只取它。
        // 否则（例如 `<main>` 里只有一句提示、正文其实在别的容器里）
        // 采信它会得到比整页更差的结果。
        val main =
            MAIN_BLOCKS
                .findAll(cleaned)
                .map { it.groupValues[2] }
                .maxByOrNull { it.length }
                ?.let { XmlText.toParagraphs(it) }
                .orEmpty()
        val paragraphs =
            if (main.isNotEmpty() && main.sumOf { it.length } * 2 >= whole.sumOf { it.length }) main else whole

        return Extracted(title, paragraphs.joinToString("\n\n"))
    }
}
