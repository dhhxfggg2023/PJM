package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.component.MarkdownBlock
import com.dhhxfggg.pjm.ui.component.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 表格解析的测试。
 *
 * ### 这组测试守的是什么
 * 默认的 CommonMark **不认** GFM 表格语法。模型极爱输出表格，
 * 不上表格扩展时整张表会作为普通段落原样显示成一串竖线 ——
 * 实测截图里「| 时间 | 异常 | 位置 |」和「|---|」全被画在了屏幕上。
 */
class MarkdownTableTest {
    private val table =
        """
        | 时间 | 异常 | 位置 |
        | --- | :---: | ---: |
        | 11:01 | IllegalStateException | main |
        | 12:47 | CorruptionException | main |
        """.trimIndent()

    @Test
    fun parsesTableBlock() {
        val blocks = MarkdownParser.parse(table)
        assertEquals(1, blocks.size)
        assertTrue("应当解析成 Table 块，实际是 ${blocks[0]}", blocks[0] is MarkdownBlock.Table)
    }

    @Test
    fun headerAndRowsAreSplit() {
        val parsed = MarkdownParser.parse(table).first() as MarkdownBlock.Table
        assertEquals(3, parsed.header.size)
        assertEquals(2, parsed.rows.size)
        // 表头文字
        assertEquals("时间", parsed.header[0].first().text)
        assertEquals("异常", parsed.header[1].first().text)
        // 数据行
        assertEquals("11:01", parsed.rows[0][0].first().text)
        assertEquals("IllegalStateException", parsed.rows[0][1].first().text)
    }

    @Test
    fun alignmentsAreRead() {
        val parsed = MarkdownParser.parse(table).first() as MarkdownBlock.Table
        assertEquals(MarkdownBlock.ColumnAlignment.START, parsed.alignments[0])
        assertEquals(MarkdownBlock.ColumnAlignment.CENTER, parsed.alignments[1])
        assertEquals(MarkdownBlock.ColumnAlignment.END, parsed.alignments[2])
    }

    @Test
    fun inlineStylesInsideCellsAreKept() {
        val md =
            """
            | a | b |
            | --- | --- |
            | **粗** | `代码` |
            """.trimIndent()
        val parsed = MarkdownParser.parse(md).first() as MarkdownBlock.Table
        assertTrue(parsed.rows[0][0].any { it.bold })
        assertTrue(parsed.rows[0][1].any { it.code })
    }

    @Test
    fun raggedRowsArePaddedToSameWidth() {
        // GFM 允许各行单元格数不一致；不补齐的话界面画出来会歪
        val md =
            """
            | a | b | c |
            | --- | --- | --- |
            | 1 |
            | 1 | 2 | 3 |
            """.trimIndent()
        val parsed = MarkdownParser.parse(md).first() as MarkdownBlock.Table
        assertEquals(3, parsed.header.size)
        assertTrue(parsed.rows.all { it.size == 3 })
    }

    @Test
    fun tableWithoutHeaderStillParses() {
        val md =
            """
            | a | b |
            | --- | --- |
            | 1 | 2 |
            """.trimIndent()
        val blocks = MarkdownParser.parse(md)
        assertTrue(blocks.first() is MarkdownBlock.Table)
    }

    @Test
    fun plainParagraphWithPipesIsNotATable() {
        // 没有分隔行时不该被当成表格 —— 否则普通句子里的 | 会被吞掉
        val blocks = MarkdownParser.parse("a | b | c")
        assertTrue(blocks.first() is MarkdownBlock.Paragraph)
    }
}
