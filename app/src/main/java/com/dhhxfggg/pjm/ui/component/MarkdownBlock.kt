package com.dhhxfggg.pjm.ui.component

/**
 * 一个 Markdown **块**。
 *
 * ### 为什么自己拆块，而不是直接用 CommonMark 的 AST
 * CommonMark 的节点树是给渲染器用的，节点类型是它自己的语义（`Paragraph`、`Emphasis`……）。
 * 我们要的是「界面上能画出来的一小块」—— 一段正文、一个标题、一个代码块。
 * 直接把 AST 暴露给 Compose 会让界面跟着 CommonMark 的内部结构走，
 * 换个版本就可能变。
 *
 * 所以这里定一套**自己的**块模型：CommonMark 只负责把文本变成块，
 * 界面只认这些块。两边之间只有这一个转换点。
 */
sealed interface MarkdownBlock {
    /** 块的类型标记，界面据此选样式 */
    val kind: String

    /** 标题块 */
    data class Heading(
        val level: Int,
        val spans: List<MarkdownSpan>,
    ) : MarkdownBlock {
        override val kind: String = KIND

        companion object {
            const val KIND = "heading"
        }
    }

    /** 正文段落 */
    data class Paragraph(
        val spans: List<MarkdownSpan>,
    ) : MarkdownBlock {
        override val kind: String = KIND

        companion object {
            const val KIND = "paragraph"
        }
    }

    /**
     * 代码块。
     *
     * @property language 语言标识（围栏后的字符串），null 表示没标
     * @property code 代码正文
     * @property closed 围栏是否闭合。
     *   **流式时围栏常常还没闭合** —— 正在输出代码块时，最后那个 ``` 还没到。
     *   未闭合的代码块不能显示「复制」按钮：复制出来的内容是半截的。
     */
    data class Code(
        val language: String?,
        val code: String,
        val closed: Boolean,
    ) : MarkdownBlock {
        override val kind: String = KIND

        companion object {
            const val KIND = "code"
        }
    }

    /** 列表（一层，含子项） */
    data class Bullet(
        val ordered: Boolean,
        val startNumber: Int,
        val items: List<ListItem>,
    ) : MarkdownBlock {
        override val kind: String = KIND

        companion object {
            const val KIND = "list"
        }
    }

    /** 列表里的一项 */
    data class ListItem(
        val blocks: List<MarkdownBlock>,
    )

    /** 引用 */
    data class Quote(
        val blocks: List<MarkdownBlock>,
    ) : MarkdownBlock {
        override val kind: String = KIND

        companion object {
            const val KIND = "quote"
        }
    }

    /** 分隔线 */
    data object Divider : MarkdownBlock {
        override val kind: String = KIND

        const val KIND = "divider"
    }

    /**
     * 表格（GFM 语法）。
     *
     * ### 为什么需要专门的块
     * 模型非常爱用表格（「| 时间 | 异常 |」这种）。默认的 CommonMark
     * **不含**表格语法，于是整张表被当成普通段落原样显示 ——
     * 用户看到的是一串竖线和横线，完全没法读（实测就是这样）。
     *
     * @property header 表头单元格（可能为空列表：GFM 允许无表头的表格）
     * @property rows 数据行；每行的单元格数与 [header] 一致（解析器会补齐）
     * @property alignments 每列的对齐方式，长度与列数一致
     */
    data class Table(
        val header: List<List<MarkdownSpan>>,
        val rows: List<List<List<MarkdownSpan>>>,
        val alignments: List<ColumnAlignment> = emptyList(),
    ) : MarkdownBlock {
        override val kind: String = KIND

        companion object {
            const val KIND = "table"
        }
    }

    /** 表格列对齐 */
    enum class ColumnAlignment {
        START,
        CENTER,
        END,
    }

    companion object {
        const val KIND = "block"
    }
}

/**
 * 行内片段：一小段**带样式**的文字。
 *
 * ### 为什么不用「行内标记串」再扫一遍
 * 用 `**粗体**` 这样的标记串当中间表示，再由界面扫一次拆成片段，
 * 看着省一层结构，其实会**出错**：原文里本来就有的 `*` 和 `` ` ``
 * （比如 `a*b*c`、`` 用 ` 引用 ``）会被第二次扫描误判成强调或行内代码，
 * 结果是**显示出来的字和模型说的不一样**。
 *
 * 一次解析成结构化片段，界面只做「样式 → AnnotatedString」的映射，没有歧义。
 */
data class MarkdownSpan(
    /** 文字本身 */
    val text: String,
    /** 是否加粗 */
    val bold: Boolean = false,
    /** 是否斜体 */
    val italic: Boolean = false,
    /** 是否行内代码 */
    val code: Boolean = false,
    /** 链接目标，仅链接片段有值 */
    val link: String? = null,
) {
    /** 是否有任何特殊样式 */
    val hasStyle: Boolean get() = bold || italic || code || link != null
}
