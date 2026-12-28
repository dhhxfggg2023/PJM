@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.component

import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

/**
 * Markdown 解析：把文本变成界面能画的 [MarkdownBlock]。
 *
 * ### 为什么用 CommonMark 而不是自己写正则
 * 正则写 Markdown 解析器是一个必然出错的方向：嵌套列表、代码块里的 `#`、
 * 引用里的代码块……每种边界情况都要单独处理，而且处理不好就是**显示错乱**。
 * CommonMark 是规范的标准实现，零运行时依赖，行为可预期。
 *
 * ### 解析在**后台线程**做
 * [Parser.parse] 是线程安全的（每次调用有独立状态），但它**不便宜**：
 * 几十 KB 的文档已是毫秒级开销。
 * 流式输出时每来一批 token 就重解析一次，放在主线程会掉帧。
 * 所以解析放在 `Dispatchers.Default`，结果再回主线程。
 *
 * ### HTML 一律当纯文本
 * 模型可能输出 `<script>` 或 `<img onerror=...>`。
 * 这里**不解析** HTML —— [HtmlInline] / [HtmlBlock] 的内容按原样当文字显示。
 * Compose 的 `Text` 本来也不执行 HTML，不存在执行风险；
 * 但要**显示出来**（而不是静默丢掉），否则用户看到的内容和模型说的对不上。
 */
object MarkdownParser {
    /** 按「换行」处理的 HTML 行内标签 */
    private val BR_TAGS = setOf("<br>", "<br/>", "<br />", "</br>")

    /**
     * 解析器实例。
     *
     * CommonMark 的 `Parser` 不可变且线程安全，可以复用一个 —— 每次 parse 都有独立状态。
     *
     * ### 为什么要挂表格扩展
     * 默认的 CommonMark **不认** GFM 表格语法。模型极爱输出表格，
     * 不解析的话整张表会作为普通段落原样显示成一串竖线 ——
     * 实测截图里就是这样：「| 时间 | 异常 | 位置 |」和「|---|」全被画了出来。
     */
    private val parser: Parser =
        Parser
            .builder()
            .extensions(listOf(TablesExtension.create()))
            .build()

    /**
     * 解析成块列表。
     *
     * @param markdown Markdown 源文本
     */
    fun parse(markdown: String): List<MarkdownBlock> {
        if (markdown.isBlank()) return emptyList()
        val document = parser.parse(markdown)
        val blocks = mutableListOf<MarkdownBlock>()
        var child = document.firstChild
        while (child != null) {
            blockOf(child)?.let { blocks.add(it) }
            child = child.next
        }
        return blocks
    }

    /** 解析；null 与空白都当空 */
    fun parseOrEmpty(markdown: String?): List<MarkdownBlock> = if (markdown.isNullOrBlank()) emptyList() else parse(markdown)

    /** 一个块级节点 → 一个界面块 */
    private fun blockOf(node: org.commonmark.node.Node): MarkdownBlock? =
        when (node) {
            is Heading ->
                MarkdownBlock.Heading(
                    level = node.level,
                    spans = inlineSpans(node),
                )

            is Paragraph ->
                MarkdownBlock.Paragraph(spans = inlineSpans(node))

            is FencedCodeBlock ->
                MarkdownBlock.Code(
                    language = node.info?.trim()?.takeIf { it.isNotEmpty() },
                    code = node.literal.orEmpty(),
                    // 流式时围栏常常还没闭合 —— 未闭合时不能显示复制按钮
                    closed = node.closingFenceLength != null,
                )

            is IndentedCodeBlock ->
                MarkdownBlock.Code(language = null, code = node.literal.orEmpty(), closed = true)

            is BulletList ->
                MarkdownBlock.Bullet(ordered = false, startNumber = 0, items = itemsOf(node))

            is OrderedList ->
                MarkdownBlock.Bullet(ordered = true, startNumber = node.startNumber, items = itemsOf(node))

            is BlockQuote ->
                MarkdownBlock.Quote(blocks = childBlocks(node))

            is ThematicBreak -> MarkdownBlock.Divider

            is TableBlock -> tableOf(node)

            // HTML 块：按原样当纯文本显示
            is HtmlBlock -> MarkdownBlock.Paragraph(spans = listOf(MarkdownSpan(node.literal.orEmpty())))

            else -> null
        }

    /** 列表项：每个项自己也是一个块序列 */
    private fun itemsOf(list: org.commonmark.node.Node): List<MarkdownBlock.ListItem> {
        val items = mutableListOf<MarkdownBlock.ListItem>()
        var item = list.firstChild
        while (item != null) {
            if (item is ListItem) {
                items.add(MarkdownBlock.ListItem(blocks = childBlocks(item)))
            }
            item = item.next
        }
        return items
    }

    /** 取子节点里的块 */
    private fun childBlocks(parent: org.commonmark.node.Node): List<MarkdownBlock> {
        val blocks = mutableListOf<MarkdownBlock>()
        var child = parent.firstChild
        while (child != null) {
            blockOf(child)?.let { blocks.add(it) }
            child = child.next
        }
        return blocks
    }

    /**
     * 表格节点 → [MarkdownBlock.Table]。
     *
     * 行/单元格的行内内容复用 [inlineSpans]，所以表里也能有粗体、行内代码。
     * 列对齐来自 GFM 的分隔行（`:---` / `:---:` / `---:`），
     * 扩展把它解析成 [TableBlock.getAlignments]。
     *
     * ### 节点结构
     * `TableBlock` 的子节点只有 `TableHead` 与 `TableBody` 两种：
     * 表头在 `TableHead` 里（它本身就是一个 `TableRow`），
     * 数据行在 `TableBody` 里。直接在 `TableBlock` 上遍历 `TableRow` 会一个都拿不到。
     */
    private fun tableOf(table: TableBlock): MarkdownBlock.Table {
        var headRow: TableRow? = null
        val bodyRows = mutableListOf<TableRow>()

        var child = table.firstChild
        while (child != null) {
            when (child) {
                // TableHead / TableBody 都是**容器**（不是 TableRow 子类），
                // 里面才装着 TableRow。直接把它们当行用会一行都读不到，
                // 结果就是解析出 0 列。
                is TableHead -> headRow = child.firstChild as? TableRow
                is TableBody -> {
                    var row = child.firstChild
                    while (row != null) {
                        if (row is TableRow) bodyRows.add(row)
                        row = row.next
                    }
                }
            }
            child = child.next
        }

        val headerCells = headRow?.let { rowCellsOf(it) }.orEmpty()
        val rows = bodyRows.map { rowCellsOf(it) }

        // 补齐/截断到同一列数：GFM 允许各行单元格数不一致，
        // 不齐的话界面画出来的表格会歪。
        val width = maxOf(headerCells.size, rows.maxOfOrNull { it.size } ?: 0)
        val pad: (List<List<MarkdownSpan>>) -> List<List<MarkdownSpan>> = { cells ->
            List(width) { index -> cells.getOrElse(index) { listOf(MarkdownSpan("")) } }
        }

        // 对齐方式挂在**表头单元格**上（GFM 的对齐来自分隔行），
        // 不在表块上 —— 表块只有 getAlignments() 的内部实现，没有公开访问器。
        val alignments =
            headRow
                ?.let { row ->
                    val list = mutableListOf<MarkdownBlock.ColumnAlignment>()
                    var cell = row.firstChild
                    while (cell != null) {
                        if (cell is TableCell) {
                            list.add(
                                when (cell.alignment) {
                                    TableCell.Alignment.CENTER -> MarkdownBlock.ColumnAlignment.CENTER
                                    TableCell.Alignment.RIGHT -> MarkdownBlock.ColumnAlignment.END
                                    else -> MarkdownBlock.ColumnAlignment.START
                                },
                            )
                        }
                        cell = cell.next
                    }
                    list
                }.orEmpty()

        return MarkdownBlock.Table(
            header = if (headerCells.isEmpty()) emptyList() else pad(headerCells),
            rows = rows.map { pad(it) },
            alignments = alignments.take(width),
        )
    }

    /** 一个行节点的所有单元格，每个单元格是一串行内片段 */
    private fun rowCellsOf(row: org.commonmark.node.Node): List<List<MarkdownSpan>> {
        val cells = mutableListOf<List<MarkdownSpan>>()
        var child = row.firstChild
        while (child != null) {
            if (child is TableCell) cells.add(inlineSpans(child))
            child = child.next
        }
        return cells
    }

    /**
     * 取块里的行内内容，拆成带样式的片段。
     *
     * 一次解析成结构化片段（而不是标记串再扫一遍）——
     * 理由见 [MarkdownSpan] 的注释。
     */
    private fun inlineSpans(parent: org.commonmark.node.Node): List<MarkdownSpan> {
        val spans = mutableListOf<MarkdownSpan>()
        var child = parent.firstChild
        while (child != null) {
            appendInline(child, spans)
            child = child.next
        }
        // 整块都是空的（比如段落里只有一张图片）：给一个空片段，
        // 否则界面会画出一个 0 高度的 Text，块间距会莫名出现。
        if (spans.isEmpty()) spans.add(MarkdownSpan(""))
        return spans
    }

    /**
     * 递归拆行内节点。
     *
     * @param bold 当前是否在粗体内
     * @param italic 当前是否在斜体内
     */
    private fun appendInline(
        node: org.commonmark.node.Node,
        out: MutableList<MarkdownSpan>,
        bold: Boolean = false,
        italic: Boolean = false,
    ) {
        when (node) {
            is Text ->
                out.add(MarkdownSpan(node.literal.orEmpty(), bold = bold, italic = italic))

            is SoftLineBreak -> out.add(MarkdownSpan("\n", bold = bold, italic = italic))

            is HardLineBreak -> out.add(MarkdownSpan("\n", bold = bold, italic = italic))

            is Code -> out.add(MarkdownSpan(node.literal.orEmpty(), code = true))

            is Emphasis -> {
                var child = node.firstChild
                while (child != null) {
                    appendInline(child, out, bold = bold, italic = true)
                    child = child.next
                }
            }

            is StrongEmphasis -> {
                var child = node.firstChild
                while (child != null) {
                    appendInline(child, out, bold = true, italic = italic)
                    child = child.next
                }
            }

            is Link -> {
                // 链接文字本身也要保留样式（`**[粗的链接](x)**` 这种嵌套）
                var child = node.firstChild
                val text = StringBuilder()
                while (child != null) {
                    val nested = mutableListOf<MarkdownSpan>()
                    appendInline(child, nested, bold = bold, italic = italic)
                    nested.forEach { text.append(it.text) }
                    child = child.next
                }
                val destination = node.destination.orEmpty()
                out.add(
                    MarkdownSpan(
                        text = text.toString(),
                        bold = bold,
                        italic = italic,
                        link = destination.takeIf { it.isNotEmpty() },
                    ),
                )
            }

            // 图片：只留替代文字，图本身不加载
            // （模型输出的图片链接通常是幻觉的，自动加载既慢又可能打到陌生站点）
            is Image -> {
                var child = node.firstChild
                val alt = StringBuilder()
                while (child != null) {
                    val nested = mutableListOf<MarkdownSpan>()
                    appendInline(child, nested)
                    nested.forEach { alt.append(it.text) }
                    child = child.next
                }
                if (alt.isNotEmpty()) out.add(MarkdownSpan(alt.toString(), bold = bold, italic = italic))
            }

            // HTML 行内：按原样当文字
            //
            // 例外是 `<br>`：模型的表格里常用它换行（「11:01<br>11:02:40」）。
            // 原样显示会让单元格里出现一串字面的 `<br>` —— 实测截图里就是这样，
            // 读起来像数据被污染了。它本来就是「换行」的意思，按换行处理才对。
            is HtmlInline -> {
                val literal = node.literal.orEmpty()
                if (literal.trim().lowercase() in BR_TAGS) {
                    out.add(MarkdownSpan("\n", bold = bold, italic = italic))
                } else {
                    out.add(MarkdownSpan(literal, bold = bold, italic = italic))
                }
            }

            else -> {
                var child = node.firstChild
                while (child != null) {
                    appendInline(child, out, bold = bold, italic = italic)
                    child = child.next
                }
            }
        }
    }
}
