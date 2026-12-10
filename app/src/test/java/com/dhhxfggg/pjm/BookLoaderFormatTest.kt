package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.BookFormat
import com.dhhxfggg.pjm.domain.reader.BookLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 电子书格式解析的回归测试：EPUB / HTML / Markdown（FB2 不在范围内）。
 *
 * 测试书是 app/src/test/resources/books/ 下的极小样本；测试把资源字节复制进
 * JUnit 临时目录再交给 BookLoader，全程纯 JVM，不启动 Android、不引 Robolectric。
 */
class BookLoaderFormatTest {
    /** 把 resources 里的样本复制成给定名字的临时文件（扩展名决定 BookFormat 分支） */
    private fun fixture(
        resource: String,
        fileName: String,
    ): File {
        val bytes = javaClass.getResourceAsStream("/books/$resource")!!.use { it.readBytes() }
        val file = File.createTempFile("pjm-book-", "-$fileName")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file
    }

    // ---------------- EPUB ----------------

    @Test
    fun epubReadsParagraphsAndChapters() {
        val doc = BookLoader.load(fixture("minimal.epub", "minimal.epub"))
        assertNotNull("极小 EPUB 必须能打开", doc)
        doc!!
        assertEquals(BookFormat.EPUB, doc.format)
        assertTrue("应取到两章正文", doc.paragraphs.size >= 4)
        assertTrue(doc.paragraphs.any { it.contains("夜色落在窗台上") })
        assertTrue(doc.paragraphs.any { it.contains("天亮得很慢") })
        assertEquals(2, doc.chapters.size)
        assertEquals("第一章 起始", doc.chapters[0].title)
        assertEquals("第二章 继续", doc.chapters[1].title)
    }

    @Test
    fun epubReadsMetadataAndChapterOrder() {
        val doc = BookLoader.load(fixture("minimal.epub", "minimal.epub"))!!
        assertEquals("测试之书", doc.title)
        assertEquals("测试作者", doc.author)
        // nav 里的标题覆盖了 XHTML 的 h1，且章节起点严格递增
        assertTrue(doc.chapters[0].startParagraph < doc.chapters[1].startParagraph)
        assertEquals(1, doc.chapterIndexAt(doc.chapters[1].startParagraph))
    }

    @Test
    fun corruptZipReturnsNullWithoutCrash() {
        assertNull(BookLoader.load(fixture("corrupt.epub", "corrupt.epub")))
    }

    // ---------------- HTML ----------------

    @Test
    fun htmlReadsParagraphsAndHeadings() {
        val doc = BookLoader.load(fixture("minimal.html", "minimal.html"))
        assertNotNull(doc)
        doc!!
        assertEquals(BookFormat.HTML, doc.format)
        assertEquals("网页书名", doc.title)
        assertTrue(doc.paragraphs.any { it.contains("夜色温柔") })
        assertTrue(doc.paragraphs.any { it.contains("灯火可亲") })
        assertFalse("不应把标签带进正文", doc.paragraphs.any { it.contains("<p>") })
        // 块级标签必须转成真正换行：标题精确等于标签文本，不带字面量 \n 尾巴，
        // HtmlText.headings 的精确匹配才能定位到章节。
        assertEquals(2, doc.chapters.size)
        assertEquals("第一章 开端", doc.chapters[0].title)
        assertEquals("第二节 转折", doc.chapters[1].title)
        assertTrue(doc.chapters[0].startParagraph < doc.chapters[1].startParagraph)
    }

    // ---------------- Markdown ----------------

    @Test
    fun markdownStripsInlineMarksAndKeepsBlocks() {
        val doc = BookLoader.load(fixture("minimal.md", "minimal.md"))
        assertNotNull(doc)
        doc!!
        assertEquals(BookFormat.MARKDOWN, doc.format)
        assertEquals("测试书稿", doc.title)
        assertTrue(doc.paragraphs.any { it.contains("加粗") && it.contains("斜体") && it.contains("链接") })
        assertFalse("行内标记应被去掉", doc.paragraphs.any { it.contains("**") })
        assertTrue("列表符号应转成可读前缀", doc.paragraphs.any { it.startsWith("· ") })
        assertTrue("代码块内容应保留", doc.paragraphs.any { it == "code line one" })
    }

    @Test
    fun markdownHeadingsBecomeChapters() {
        val doc = BookLoader.load(fixture("minimal.md", "minimal.md"))!!
        // 一级标题是书名，两个二级标题是章
        assertEquals(3, doc.chapters.size)
        assertEquals("测试书稿", doc.chapters[0].title)
        assertEquals("第一章 风起", doc.chapters[1].title)
        assertEquals("第二章 云涌", doc.chapters[2].title)
        assertTrue(doc.chapters[1].startParagraph < doc.chapters[2].startParagraph)
    }

    // ---------------- 通用规整 ----------------

    @Test
    fun splitsOversizedParagraphAtSentenceBoundary() {
        // 造一段远超单段上限的文本，中间带句末标点
        val sentence = "夜色落在窗台上，他合上了书。"
        val long = sentence.repeat(300)
        val paragraphs = BookLoader.toParagraphs(long)
        assertTrue("超长行必须被切开", paragraphs.size > 1)
        assertTrue("每段都应在上限内", paragraphs.all { it.length <= 2000 })
        assertTrue("所有内容都要保留", paragraphs.joinToString("") == long)
    }

    @Test
    fun splitsOversizedParagraphWithoutPunctuation() {
        // 没有句末标点时按硬切处理，同样不能崩、不能漏字
        val long = "A".repeat(5000)
        val paragraphs = BookLoader.toParagraphs(long)
        assertTrue(paragraphs.size >= 3)
        assertTrue(paragraphs.all { it.length <= 2000 })
        assertEquals(5000, paragraphs.sumOf { it.length })
    }

    @Test
    fun txtOverEightMegabytesIsNotTruncated() {
        // 旧版 TXT 在 8MB 处强行截断，长篇小说看一半就断；
        // 流式读取后 9MB 文本必须完整保留，不再标 truncated。
        val file = File.createTempFile("pjm-book-9mb-", ".txt")
        file.deleteOnExit()
        val line = ("夜色落在窗台上，他合上了书。\n").toByteArray(Charsets.UTF_8)
        file.outputStream().buffered().use { out ->
            val target = 9L * 1024 * 1024
            var written = 0L
            while (written < target) {
                out.write(line)
                written += line.size
            }
        }
        val doc = BookLoader.load(file)
        assertNotNull(doc)
        assertTrue("9MB TXT 不应被截断", !doc!!.truncated)
    }

    @Test
    fun truncationMarkerIsSetForOversizedFile() {
        // 超过读取上限时必须标记 truncated，UI 才会提示「只加载了前一部分」。
        val txtFile = File.createTempFile("pjm-book-limit-", ".txt")
        txtFile.deleteOnExit()
        txtFile.writeText("A".repeat(4096))
        val limited = BookLoader.loadText(txtFile, maxBytes = 1024L)
        assertNotNull(limited)
        assertTrue("超过读取上限必须标记截断", limited!!.truncated)

        val mdFile = File.createTempFile("pjm-book-large-", ".md")
        mdFile.deleteOnExit()
        mdFile.writeBytes(ByteArray((BookLoader.TEXT_READ_LIMIT_BYTES + 1024).toInt()) { 'a'.code.toByte() })
        val mdDoc = BookLoader.load(mdFile)
        assertNotNull(mdDoc)
        assertTrue("超过上限的 Markdown 必须标记截断", mdDoc!!.truncated)
    }
}
