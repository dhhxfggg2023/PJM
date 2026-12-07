package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.BookFormat
import com.dhhxfggg.pjm.domain.reader.BookLoader
import com.dhhxfggg.pjm.domain.reader.MobiText
import com.dhhxfggg.pjm.domain.reader.RtfText
import com.dhhxfggg.pjm.domain.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 新增电子书格式（DOCX / ODT / RTF / MOBI）的解析回归测试。
 *
 * 这组测试用**真实结构**构造最小样本：每种格式都按规范手写字节/XML，
 * 而不是伪造一个「看起来像」的文件 —— 用假样本测出的「通过」没有意义。
 */
class BookFormatSupportTest {
    private fun tempFile(
        name: String,
        bytes: ByteArray,
    ): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "pjmfmt_" + System.nanoTime()).apply { mkdirs() }
        return File(dir, name).apply { writeBytes(bytes) }
    }

    // ---------------- DOCX ----------------

    private fun docxBytes(bodyXml: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""".toByteArray(),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$bodyXml</w:body></w:document>""".toByteArray(),
            )
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun docxPara(text: String): String = """<w:p><w:r><w:t>$text</w:t></w:r></w:p>"""

    private fun docxHeading(
        text: String,
        level: Int,
    ): String = """<w:p><w:pPr><w:pStyle w:val="Heading$level"/></w:pPr><w:r><w:t>$text</w:t></w:r></w:p>"""

    @Test
    fun readsDocxParagraphsAndHeadings() {
        val body =
            docxHeading("第一章 起点", 1) +
                docxPara("这是第一段正文。") +
                docxPara("这是第二段正文。") +
                docxHeading("第一节 细节", 2) +
                docxPara("第二节下的内容。")
        val file = tempFile("sample.docx", docxBytes(body))
        val doc = BookLoader.load(file)
        assertNotNull("DOCX 必须能解析，实际为 null", doc)
        assertEquals(BookFormat.DOCX, doc!!.format)
        assertEquals(
            listOf("第一章 起点", "这是第一段正文。", "这是第二段正文。", "第一节 细节", "第二节下的内容。"),
            doc.paragraphs,
        )
        // 标题必须进目录，且层级正确（0 = 卷/章，1 = 节）
        assertEquals(2, doc.chapters.size)
        assertEquals("第一章 起点", doc.chapters[0].title)
        assertEquals(0, doc.chapters[0].level)
        assertEquals(0, doc.chapters[0].startParagraph)
        assertEquals("第一节 细节", doc.chapters[1].title)
        assertEquals(1, doc.chapters[1].level)
        assertEquals(3, doc.chapters[1].startParagraph)
    }

    @Test
    fun docxKeepsTextSplitAcrossRuns() {
        // 一个段落里多个 run（Word 里很常见，改过格式就会拆 run）：
        // 文字必须拼成一句，不能在 run 边界黏在一起或丢掉空格
        val body = """<w:p><w:r><w:t>Hello </w:t></w:r><w:r><w:t>World</w:t></w:r></w:p>"""
        val doc = BookLoader.load(tempFile("runs.docx", docxBytes(body)))
        assertNotNull(doc)
        assertEquals(listOf("Hello World"), doc!!.paragraphs)
    }

    @Test
    fun docxWithNoBodyReturnsNull() {
        val doc = BookLoader.load(tempFile("empty.docx", docxBytes("")))
        assertNull("没有正文的 DOCX 应返回 null，而不是空书", doc)
    }

    // ---------------- ODT ----------------

    private fun odtBytes(bodyXml: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.text".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.xml"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8"?><office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:text>$bodyXml</office:text></office:body></office:document-content>""".toByteArray(),
            )
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun readsOdtParagraphsAndOutlineLevels() {
        val body =
            """<text:h text:outline-level="1">卷首</text:h>""" +
                """<text:p>正文一。</text:p>""" +
                """<text:h text:outline-level="2">小节</text:h>""" +
                """<text:p>正文二。</text:p>"""
        val doc = BookLoader.load(tempFile("sample.odt", odtBytes(body)))
        assertNotNull("ODT 必须能解析，实际为 null", doc)
        assertEquals(BookFormat.ODT, doc!!.format)
        assertEquals(listOf("卷首", "正文一。", "小节", "正文二。"), doc.paragraphs)
        assertEquals(2, doc.chapters.size)
        // outline-level=1 → level 0；=2 → level 1
        assertEquals(0, doc.chapters[0].level)
        assertEquals(1, doc.chapters[1].level)
        assertEquals(2, doc.chapters[1].startParagraph)
    }

    @Test
    fun odtSpacesAndLineBreaksArePreserved() {
        val body = """<text:p>a<text:s/>b<text:tab/>c<text:line-break/>d</text:p>"""
        val doc = BookLoader.load(tempFile("spaces.odt", odtBytes(body)))
        assertNotNull(doc)
        // 连续空白会压成一个空格；line-break 变成换行使段落被切开
        assertEquals(2, doc!!.paragraphs.size)
        assertTrue("第一段应保留空格/制表：" + doc.paragraphs[0], doc.paragraphs[0].contains("a b"))
    }

    // ---------------- RTF ----------------

    @Test
    fun readsPlainRtf() {
        val rtf = """{\rtf1\ansi\ansicpg1252{\fonttbl{\f0 Arial;}}\f0 First paragraph.\par Second paragraph.\par}"""
        val paragraphs = RtfText.toParagraphs(rtf.toByteArray(Charsets.US_ASCII))
        assertEquals(listOf("First paragraph.", "Second paragraph."), paragraphs)
    }

    @Test
    fun readsGbkRtfWithHexEscapes() {
        // 中文 RTF 的典型形态：\ansicpg936 + \'hh\'hh 双字节转义。
        // 「中文」的 GBK 是 D6 D0 CE C4
        val rtf = """{\rtf1\ansi\ansicpg936{\fonttbl{\f0 SimSun;}}\f0 \'d6\'d0\'ce\'c4\par}"""
        val paragraphs = RtfText.toParagraphs(rtf.toByteArray(Charsets.US_ASCII))
        assertEquals(listOf("中文"), paragraphs)
    }

    @Test
    fun readsRtfUnicodeEscapes() {
        // \uN? 形式：0x4E2D = 中，0x6587 = 文
        val rtf = """{\rtf1\ansi{\fonttbl{\f0 Arial;}}\f0 \u20013?\u25991?\par}"""
        val paragraphs = RtfText.toParagraphs(rtf.toByteArray(Charsets.US_ASCII))
        assertEquals(listOf("中文"), paragraphs)
    }

    @Test
    fun rtfSkipsPicturesAndFontTable() {
        // 图片组 {\pict ...} 与字体表里的文字都不能进正文
        val rtf =
            """{\rtf1\ansi{\fonttbl{\f0 Arial;}}{\pict\pngblip 89504e47}Only this.\par}"""
        val paragraphs = RtfText.toParagraphs(rtf.toByteArray(Charsets.US_ASCII))
        assertEquals(listOf("Only this."), paragraphs)
    }

    @Test
    fun rtfEndToEndThroughLoader() {
        val rtf = """{\rtf1\ansi{\fonttbl{\f0 Arial;}}Chapter One\par Body text here.\par}"""
        val doc = BookLoader.load(tempFile("book.rtf", rtf.toByteArray(Charsets.US_ASCII)))
        assertNotNull("RTF 必须能解析，实际为 null", doc)
        assertEquals(BookFormat.RTF, doc!!.format)
        assertTrue(doc.paragraphs.contains("Chapter One"))
    }

    // ---------------- MOBI ----------------

    /** 按 PalmDB 结构构造一个最小 MOBI：1 条记录头 + N 条未压缩正文记录 */
    private fun mobiBytes(
        text: String,
        encryptionType: Int = 0,
        compression: Int = 1,
    ): ByteArray {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        // 正文切两条记录，验证多条记录的拼接
        val half = textBytes.size / 2
        val records = listOf(textBytes.copyOfRange(0, half), textBytes.copyOfRange(half, textBytes.size))

        // 记录 0：PalmDOC 头(16 字节) + MOBI 头(488 字节)
        val rec0 = ByteArray(16 + 488)
        // PalmDOC 头
        rec0.putU16(0, compression)
        rec0.putU32(4, textBytes.size) // 未压缩文本长度
        rec0.putU16(8, records.size) // 记录数
        rec0.putU16(10, 1000) // 记录大小
        rec0.putU16(12, encryptionType) // 加密类型：0 = 未加密
        // MOBI 头（从偏移 16 起）
        "MOBI".toByteArray(Charsets.US_ASCII).copyInto(rec0, 16)
        rec0.putU32(20, 488) // 头长度
        rec0.putU32(24, 2) // MOBI 类型 = book
        rec0.putU32(28, 65001) // 文本编码 = UTF-8

        val allRecords = listOf(rec0) + records
        // PalmDB 头固定 78 字节 + 记录索引（每条 8 字节）
        val headerSize = 78 + allRecords.size * 8
        val out = ByteArray(headerSize + allRecords.sumOf { it.size })
        // 偏移 0..31：数据库名
        val name = "TestBook".toByteArray(Charsets.US_ASCII)
        name.copyInto(out, 0)
        // 偏移 76..77：记录数（小端）
        out.putU16(76, allRecords.size)
        // 记录索引表
        var offset = headerSize
        allRecords.forEachIndexed { i, rec ->
            out.putU32(78 + i * 8, offset)
            offset += rec.size
        }
        // 记录内容
        var cursor = headerSize
        allRecords.forEach { rec ->
            rec.copyInto(out, cursor)
            cursor += rec.size
        }
        return out
    }

    private fun ByteArray.putU16(
        at: Int,
        value: Int,
    ) {
        this[at] = (value and 0xFF).toByte()
        this[at + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun ByteArray.putU32(
        at: Int,
        value: Int,
    ) {
        this[at] = (value and 0xFF).toByte()
        this[at + 1] = ((value shr 8) and 0xFF).toByte()
        this[at + 2] = ((value shr 16) and 0xFF).toByte()
        this[at + 3] = ((value shr 24) and 0xFF).toByte()
    }

    @Test
    fun readsUncompressedMobi() {
        val bytes = mobiBytes("<p>Hello MOBI</p><p>Second para</p>")
        // 先自检样本结构，避免把「样本造错」误判成「解析器有 bug」
        val recordCount = (bytes[76].toInt() and 0xFF) or ((bytes[77].toInt() and 0xFF) shl 8)
        assertEquals(
            "样本应为 PalmDB：记录数应为 3",
            3,
            recordCount,
        )
        val rec0Offset =
            (bytes[78].toInt() and 0xFF) or
                ((bytes[79].toInt() and 0xFF) shl 8) or
                ((bytes[80].toInt() and 0xFF) shl 16) or
                ((bytes[81].toInt() and 0xFF) shl 24)
        assertEquals("记录 0 应紧接索引表", 78 + 3 * 8, rec0Offset)
        assertEquals(
            "记录 0 的偏移 16 处应是 MOBI",
            "MOBI",
            String(bytes, rec0Offset + 16, 4, Charsets.US_ASCII),
        )
        assertEquals(
            "记录 0 偏移 28 应是 codepage=65001",
            65001,
            (bytes[rec0Offset + 28].toInt() and 0xFF) or ((bytes[rec0Offset + 29].toInt() and 0xFF) shl 8),
        )
        val content = MobiText.read(bytes)
        assertNotNull("无 DRM 的 MOBI 必须能读，实际为 null", content)
        assertEquals(listOf("Hello MOBI", "Second para"), content!!.paragraphs)
    }

    @Test
    fun drmProtectedMobiIsRejected() {
        // 关键反向用例：有 DRM 时必须明确失败。
        // 若这里放行，用户会看到一整本乱码 —— 比报错糟得多。
        val bytes = mobiBytes("<p>secret</p>", encryptionType = 2)
        assertNull("有 DRM 的 MOBI 必须拒绝", MobiText.read(bytes))
    }

    @Test
    fun mobiEndToEndThroughLoader() {
        val doc = BookLoader.load(tempFile("book.mobi", mobiBytes("<p>MOBI body</p>")))
        assertNotNull("MOBI 必须能解析，实际为 null", doc)
        assertEquals(BookFormat.MOBI, doc!!.format)
        assertEquals(listOf("MOBI body"), doc.paragraphs)
    }

    @Test
    fun notAMobiReturnsNull() {
        assertNull(MobiText.read(ByteArray(200) { 0x41 }))
        assertNull(MobiText.read(ByteArray(0)))
    }

    // ---------------- 格式注册 ----------------

    @Test
    fun newFormatsAreRegisteredInBothPlaces() {
        // 阅读器格式表与「文本分类」必须同时包含这些后缀：
        // 只加一处会导致文件落到「其他」分类，用户根本点不到阅读器。
        val expected = listOf("docx", "odt", "rtf", "mobi")
        expected.forEach { ext ->
            assertEquals("BookFormat 缺少 $ext", ext, BookFormat.of("a.$ext")?.extensions?.firstOrNull { it == ext })
            assertTrue("TEXT_EXT 缺少 $ext（会落到「其他」分类）", FileUtils.isTextFile("a.$ext"))
        }
    }
}
