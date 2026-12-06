package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.component.MarkdownBlock
import com.dhhxfggg.pjm.ui.component.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Markdown 渲染层的契约测试。
 *
 * ### 为什么这组断言必须有
 *
 * Markdown 渲染是**给用户看的**东西，而它的失败模式很隐蔽：
 * 文字看起来都在，只是**结构错了**（粗体没了、代码块没框住、
 * 列表挤成一行）。这种错误不会崩、不会报错，
 * 用户只会觉得「这显示得怪怪的」，然后慢慢不再信任这个界面。
 *
 * 更要紧的是**内容丢失**：如果解析把某段文字吞掉了，
 * 用户看到的回答和模型说的**不是一回事** —— 那是在骗用户。
 * 所以下面专门有一条「所有文字都必须出现」的断言。
 */
class MarkdownParserTest {
    /** 取块里的全部文字 */
    private fun List<MarkdownBlock>.allText(): String =
        buildString {
            fun walk(blocks: List<MarkdownBlock>) {
                blocks.forEach { block ->
                    when (block) {
                        is MarkdownBlock.Heading -> block.spans.forEach { append(it.text) }
                        is MarkdownBlock.Paragraph -> block.spans.forEach { append(it.text) }
                        is MarkdownBlock.Code -> append(block.code)
                        is MarkdownBlock.Bullet ->
                            block.items.forEach { item -> walk(item.blocks) }

                        is MarkdownBlock.Quote -> walk(block.blocks)
                        is MarkdownBlock.Table -> {
                            block.header.forEach { cell -> cell.forEach { append(it.text) } }
                            block.rows.forEach { row ->
                                row.forEach { cell -> cell.forEach { append(it.text) } }
                            }
                        }

                        MarkdownBlock.Divider -> Unit
                    }
                }
            }
            walk(this@allText)
        }

    @Test
    fun emptyText_yieldsNoBlocks() {
        assertTrue(MarkdownParser.parse("").isEmpty())
        assertTrue(MarkdownParser.parse("   \n  ").isEmpty())
        assertTrue(MarkdownParser.parseOrEmpty(null).isEmpty())
    }

    @Test
    fun plainText_becomesOneParagraph() {
        val blocks = MarkdownParser.parse("你好，世界")
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)
    }

    @Test
    fun heading_keepsLevelAndText() {
        val blocks = MarkdownParser.parse("## 小标题")
        assertEquals(1, blocks.size)
        val heading = blocks[0] as MarkdownBlock.Heading
        assertEquals(2, heading.level)
        assertEquals("小标题", heading.spans.joinToString("") { it.text })
    }

    @Test
    fun boldText_isMarkedBold() {
        val blocks = MarkdownParser.parse("这是**粗体**字")
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        val bold = paragraph.spans.first { it.bold }
        assertEquals("粗体", bold.text)
        // 普通部分不能被误标成粗体
        assertFalse(paragraph.spans.first { it.text.contains("这是") }.bold)
    }

    @Test
    fun italicText_isMarkedItalic() {
        val blocks = MarkdownParser.parse("这是*斜体*字")
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        val italic = paragraph.spans.first { it.italic }
        assertEquals("斜体", italic.text)
    }

    @Test
    fun inlineCode_isMarkedAsCode() {
        val blocks = MarkdownParser.parse("用 `val x = 1` 声明")
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        val code = paragraph.spans.first { it.code }
        assertEquals("val x = 1", code.text)
    }

    @Test
    fun link_keepsDestination() {
        val blocks = MarkdownParser.parse("看 [文档](https://example.com/a)")
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        val link = paragraph.spans.first { it.link != null }
        assertEquals("https://example.com/a", link.link)
        assertEquals("文档", link.text)
    }

    @Test
    fun fencedCode_keepsLanguageAndContent() {
        val blocks = MarkdownParser.parse("```kotlin\nval x = 1\n```")
        val code = blocks[0] as MarkdownBlock.Code
        assertEquals("kotlin", code.language)
        assertTrue(code.code.contains("val x = 1"))
        assertTrue(code.closed)
    }

    @Test
    fun unclosedFence_isMarkedNotClosed() {
        // 流式输出代码块时围栏常常还没闭合 ——
        // 未闭合的代码块不能显示「复制」按钮：复制出来的是半截。
        val blocks = MarkdownParser.parse("```kotlin\nval x = 1\n")
        val code = blocks[0] as MarkdownBlock.Code
        assertFalse(code.closed)
    }

    @Test
    fun bulletList_producesItemsWithMarkers() {
        val blocks = MarkdownParser.parse("- 甲\n- 乙\n")
        val list = blocks[0] as MarkdownBlock.Bullet
        assertFalse(list.ordered)
        assertEquals(2, list.items.size)
    }

    @Test
    fun orderedList_keepsStartNumber() {
        val blocks = MarkdownParser.parse("3. 甲\n4. 乙\n")
        val list = blocks[0] as MarkdownBlock.Bullet
        assertTrue(list.ordered)
        assertEquals(3, list.startNumber)
    }

    @Test
    fun quote_wrapsItsBlocks() {
        val blocks = MarkdownParser.parse("> 引用内容")
        val quote = blocks[0] as MarkdownBlock.Quote
        assertEquals(1, quote.blocks.size)
    }

    @Test
    fun thematicBreak_becomesDivider() {
        val blocks = MarkdownParser.parse("---")
        assertTrue(blocks[0] is MarkdownBlock.Divider)
    }

    @Test
    fun html_isKeptAsPlainText() {
        // 模型可能输出 <script>。不解析，但**要显示出来** ——
        // 静默丢掉会让用户看到的内容和模型说的对不上。
        val blocks = MarkdownParser.parse("<script>alert(1)</script>")
        val text = blocks.allText()
        assertTrue(text.contains("script"))
        assertTrue(text.contains("alert(1)"))
    }

    @Test
    fun emphasisMarkers_insideCodeSpan_areNotTreatedAsEmphasis() {
        // 这是「标记串当中间表示」那条路的典型翻车点：
        // 代码里的 `**x**` 如果被第二次扫描，会变成「加粗的 x」——
        // 显示出来的内容就和模型说的不一样了。
        //
        // 注意：**行内的** `a*b*c` 按 CommonMark 规范**确实**是强调
        // （词内 `*` 强调是合法的），所以那条不能拿来当反例。
        // 真正的反例是代码块里的标记 —— 那里不该被当成强调。
        val blocks = MarkdownParser.parse("`**x**`")
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        val code = paragraph.spans.first { it.code }
        assertEquals("**x**", code.text)
        // 代码段里不该有被标成强调的片段
        assertFalse(paragraph.spans.any { it.italic })
    }

    @Test
    fun emphasisInsideCodeBlock_isNotParsed() {
        val blocks = MarkdownParser.parse("```\n**not bold**\n```")
        val code = blocks[0] as MarkdownBlock.Code
        assertTrue(code.code.contains("**not bold**"))
    }

    @Test
    fun literalBacktickInCodeSpan_isNotTreatedAsCode() {
        // 同上：`` ` `` 里的反引号是**内容**，不是新的代码段边界。
        val blocks = MarkdownParser.parse("`` ` ``")
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        val code = paragraph.spans.first { it.code }
        assertEquals("`", code.text)
    }

    @Test
    fun noTextIsEverLost() {
        // 最重要的一条：解析**不能吞字**。
        // 用户看到的必须和模型说的完全一致。
        val source =
            """
            # 标题

            段落里有 **粗体**、*斜体*、`代码` 和 [链接](https://example.com)。

            - 列表甲
            - 列表乙

            ```kotlin
            fun main() = println("hi")
            ```

            > 引用

            ---
            """.trimIndent()
        val text = MarkdownParser.parse(source).allText()
        listOf(
            "标题",
            "段落里有",
            "粗体",
            "斜体",
            "代码",
            "链接",
            "列表甲",
            "列表乙",
            "fun main()",
            "引用",
        ).forEach { expected ->
            assertTrue("缺少「$expected」", text.contains(expected))
        }
    }

    @Test
    fun streamingPrefix_neverThrows() {
        // 流式输出时，文本是**逐步**变长的。每一段前缀都必须能解析，
        // 不能因为「代码块还没闭合」就崩。
        val full = "标题\n\n段落\n\n```kotlin\nval x = 1\n```\n\n- 列表\n"
        for (length in 1..full.length) {
            val prefix = full.substring(0, length)
            val blocks = MarkdownParser.parse(prefix)
            assertNotNull(blocks)
        }
    }

    @Test
    fun nestedList_keepsStructure() {
        val blocks = MarkdownParser.parse("- 甲\n  - 甲一\n  - 甲二\n- 乙\n")
        val list = blocks[0] as MarkdownBlock.Bullet
        assertEquals(2, list.items.size)
        // 第一项里有子列表
        val first = list.items[0]
        assertTrue(first.blocks.any { it is MarkdownBlock.Bullet })
    }

    @Test
    fun emptyParagraph_stillProducesOneSpan() {
        // 段落里只有一张图片时，图片被换成替代文字，段落可能变空。
        // 空片段也要留着 —— 否则界面会画出 0 高度的 Text，间距会乱。
        val blocks = MarkdownParser.parse("![](x.png)")
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        assertEquals(1, paragraph.spans.size)
    }

    @Test
    fun spanWithoutStyle_hasNoStyle() {
        val blocks = MarkdownParser.parse("普通文字")
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        val span = paragraph.spans.first()
        assertFalse(span.hasStyle)
        assertNull(span.link)
    }
}
