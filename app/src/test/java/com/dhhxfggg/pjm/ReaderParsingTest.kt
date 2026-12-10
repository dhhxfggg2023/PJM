package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.HtmlText
import com.dhhxfggg.pjm.domain.reader.TextDecoding
import com.dhhxfggg.pjm.domain.reader.XmlText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阅读器两处解析缺陷的回归测试（均为实测发现）。
 *
 * 1. stripTags 用正则剥标签时，正文里的裸小于号会吞掉后续内容；
 *    实测 `<p>MATH: a < b and c > d</p>` 被剥成 `MATH: a  d`。
 * 2. 无 BOM 的纯中文 UTF-16 被判成 GB18030，整本乱码。
 */
class ReaderParsingTest {
    @Test
    fun bareLessThanInBodyIsNotSwallowed() {
        val paragraphs = XmlText.toParagraphs("<p>MATH: a < b and c > d</p>")
        assertEquals(1, paragraphs.size)
        assertTrue(
            "正文里的裸小于号不能被当成标签起点而吞掉内容，实际: ${paragraphs[0]}",
            paragraphs[0].contains("a < b") && paragraphs[0].contains("c > d"),
        )
    }

    @Test
    fun realTagsAreStillStripped() {
        assertEquals("hello", XmlText.stripTags("<p>hello</p>"))
        assertEquals("x", XmlText.stripTags("<br/><span class=\"y\">x</span>"))
        assertEquals("", XmlText.stripTags("<!-- comment -->"))
    }

    @Test
    fun unclosedBareLessThanDoesNotEatRestOfDocument() {
        val html = "<p>before</p><p>math 1 < 2</p><p>after paragraph</p>"
        val paragraphs = XmlText.toParagraphs(html)
        assertTrue("后续段落必须保留，实际: $paragraphs", paragraphs.any { it.contains("after paragraph") })
    }

    @Test
    fun pureCjkUtf16WithoutBomIsDecodedCorrectly() {
        val text = "这是一个纯中文测试没有英文数字"
        assertEquals("UTF-16LE", text, TextDecoding.decode(text.toByteArray(Charsets.UTF_16LE)))
        assertEquals("UTF-16BE", text, TextDecoding.decode(text.toByteArray(Charsets.UTF_16BE)))
    }

    /** 标题里的 HTML 实体与多余空白必须仍能在纯文本里定位到，否则目录空。 */
    @Test
    fun htmlHeadingsMatchPlainTextAfterUnescape() {
        val html =
            "<html><body>" +
                "<h1>第一章 汤姆 &amp; 杰瑞</h1><p>正文。</p>" +
                "<h2>第二章  风起  云涌</h2><p>又一段。</p>" +
                "</body></html>"
        val chapters = HtmlText.headings(html)
        assertEquals(2, chapters.size)
        assertEquals("第一章 汤姆 & 杰瑞", chapters[0].title)
        assertEquals("第二章 风起 云涌", chapters[1].title)
        assertTrue("标题定位必须落在正文段落上", chapters[0].startParagraph < chapters[1].startParagraph)
    }

    @Test
    fun utf8AndGb18030StillDecodeCorrectly() {
        val cjk = "这是一段中文内容用于测试编码识别"
        assertEquals("UTF-8", cjk, TextDecoding.decode(cjk.toByteArray(Charsets.UTF_8)))
        val gbk =
            runCatching {
                java.nio.charset.Charset
                    .forName("GB18030")
            }.getOrNull()
        if (gbk != null) {
            val decoded = TextDecoding.decode(cjk.toByteArray(gbk))
            assertTrue("GB18030 不能解成乱码，实际: $decoded", decoded.contains("中文") || decoded == cjk)
        }
    }
}
