package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.ui.theme.LucideIconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.chatSp

/**
 * Markdown 渲染器：把 [MarkdownBlock] 画成 Compose 界面。
 *
 * ### 自绘而不是引第三方库
 * 调研过 `compose-markdown` 与 `multiplatform-markdown-renderer`：
 * 前者 184KB AAR 且 README 自称 AI 生成，后者 386KB + JetBrains Markdown 617KB。
 * 本项目只需要标题/段落/列表/代码/引用/分割线这几种块，
 * 为此引入近 1MB 的依赖不划算 —— 而且第三方渲染器的样式不可控，
 * 跟项目的自绘风格（半透明卡片、圆角）也对不上。
 *
 * 项目里 `commonmark:0.33.0` 早就在依赖里了（此前一直没用），
 * 现在正好用它做解析，**零新增依赖**。
 */
@Composable
fun MarkdownContent(
    blocks: List<MarkdownBlock>,
    modifier: Modifier = Modifier,
    /** 点击链接时回调；不传就只显示样式、不可点 */
    onLinkClick: ((String) -> Unit)? = null,
    /** 点击代码块「复制」时回调；不传就不显示复制按钮 */
    onCopyCode: ((String) -> Unit)? = null,
) {
    Column(modifier = modifier) {
        blocks.forEachIndexed { index, block ->
            // 两段正文之间留得比「其他块」更宽：段与段的呼吸感全靠这一处，
            // 全都用同一个间距时，换段和换行看起来没区别。
            if (index > 0) {
                val gap =
                    if (block is MarkdownBlock.Paragraph && blocks[index - 1] is MarkdownBlock.Paragraph) {
                        PARAGRAPH_GAP
                    } else {
                        BLOCK_GAP
                    }
                Spacer(Modifier.height(gap))
            }
            MarkdownBlockView(
                block = block,
                onLinkClick = onLinkClick,
                onCopyCode = onCopyCode,
            )
        }
    }
}

/** 块间距 */
private val BLOCK_GAP = 10.dp

/**
 * 正文排版。
 *
 * ### 为什么不是 bodyMedium（14sp / 20sp）
 * 聊天里的回答是**成段读的**：一段话五六行、还要夹代码与列表。
 * 14sp 在 411dp 宽的屏上偏小，20sp 行高对中文偏挤 —— 段与段之间只靠 10dp 空隙区分，
 * 读起来是一整块灰。DeepSeek 官方客户端这块用的是 17sp / 28sp。
 *
 * 这里取 **16sp / 27sp**：中文比拉丁字母需要更大的字面，
 * 但 17sp 在本项目的字号阶梯里会与 `titleMedium` 抢层级，
 * 所以矮一档、行高给足（1.69 倍），读整段时行不会粘在一起。
 *
 * 字号与行高都乘 [LocalChatFontScale]：用户在设置里调「AI 文字大小」时，
 * 两者按同一倍数走，行距比例不变。
 */
@Composable
private fun bodyStyle(): TextStyle =
    TextStyle(
        fontSize = chatSp(16f),
        lineHeight = chatSp(27f),
    )

/** 段落之间的实际间距：比块间距大一点，否则「换段」和「换行」看起来一样 */
private val PARAGRAPH_GAP = 12.dp

/** 画一个块 */
@Composable
private fun MarkdownBlockView(
    block: MarkdownBlock,
    onLinkClick: ((String) -> Unit)?,
    onCopyCode: ((String) -> Unit)?,
) {
    when (block) {
        is MarkdownBlock.Heading -> MarkdownHeading(block, onLinkClick)
        is MarkdownBlock.Paragraph -> MarkdownParagraph(block, onLinkClick)
        is MarkdownBlock.Code -> MarkdownCode(block, onCopyCode)
        is MarkdownBlock.Bullet -> MarkdownList(block, onLinkClick, onCopyCode)
        is MarkdownBlock.Quote -> MarkdownQuote(block, onLinkClick, onCopyCode)
        is MarkdownBlock.Table -> MarkdownTable(block, onLinkClick, onCopyCode)
        MarkdownBlock.Divider -> PjmDivider(strength = PjmDividerStrength.Subtle)
    }
}

/**
 * 表格。
 *
 * ### 为什么横向可滚
 * 模型给的表格常常有 4~6 列（「时间 | 异常 | 位置 | 原因」），
 * 手机竖屏根本放不下。挤压换行会让列对不齐、彻底读不了 ——
 * 表格的价值就在对齐。所以整表横向滚动，列宽按内容自适应。
 *
 * ### 列宽怎么定
 * 不定死宽度：每列 `widthIn(min)` + 内容自然宽度，让表现最宽的一格决定列宽。
 * 定死宽度会让「时间」这种短列浪费空间、而「异常」这种长列被截断。
 */
@Composable
private fun MarkdownTable(
    block: MarkdownBlock.Table,
    onLinkClick: ((String) -> Unit)?,
    onCopyCode: ((String) -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val columnCount =
        maxOf(
            block.header.size,
            block.rows.maxOfOrNull { it.size } ?: 0,
        )
    if (columnCount == 0) return

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = scheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(0.5.dp, scheme.outlineVariant),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
        ) {
            // 表头
            if (block.header.isNotEmpty()) {
                TableRow(
                    cells = block.header,
                    alignments = block.alignments,
                    header = true,
                    onLinkClick = onLinkClick,
                    onCopyCode = onCopyCode,
                )
                PjmDivider(strength = PjmDividerStrength.Normal)
            }
            // 数据行
            block.rows.forEachIndexed { index, row ->
                if (index > 0) {
                    PjmDivider(strength = PjmDividerStrength.Subtle)
                }
                TableRow(
                    cells = row,
                    alignments = block.alignments,
                    header = false,
                    onLinkClick = onLinkClick,
                    onCopyCode = onCopyCode,
                )
            }
        }
    }
}

/** 表格里的一行 */
@Composable
private fun TableRow(
    cells: List<List<MarkdownSpan>>,
    alignments: List<MarkdownBlock.ColumnAlignment>,
    header: Boolean,
    onLinkClick: ((String) -> Unit)?,
    onCopyCode: ((String) -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (header) Modifier.background(scheme.surfaceVariant.copy(alpha = 0.35f)) else Modifier),
        verticalAlignment = Alignment.Top,
    ) {
        cells.forEachIndexed { index, spans ->
            Text(
                text =
                    spansToAnnotatedString(
                        spans = spans,
                        linkColor = scheme.primary,
                        codeColor = scheme.onSurfaceVariant,
                        onLinkClick = onLinkClick,
                    ),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                color = if (header) scheme.onSurface else scheme.onSurface.copy(alpha = 0.92f),
                textAlign =
                    when (alignments.getOrNull(index)) {
                        MarkdownBlock.ColumnAlignment.CENTER -> TextAlign.Center
                        MarkdownBlock.ColumnAlignment.END -> TextAlign.End
                        else -> TextAlign.Start
                    },
                modifier = Modifier.widthIn(min = 76.dp).padding(horizontal = 10.dp, vertical = 7.dp),
            )
        }
    }
}

/**
 * 标题。
 *
 * 级别只影响**字号与字重** —— Markdown 的 h1~h6 是六级，
 * 界面里分六级会显得闹。标题与正文的区分靠字号和字重就够了。
 */
@Composable
private fun MarkdownHeading(
    block: MarkdownBlock.Heading,
    onLinkClick: ((String) -> Unit)?,
) {
    val size =
        when (block.level) {
            1 -> chatSp(19f)
            2 -> chatSp(17f)
            else -> chatSp(16f)
        }
    Text(
        text =
            spansToAnnotatedString(
                spans = block.spans,
                linkColor = MaterialTheme.colorScheme.primary,
                codeColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onLinkClick = onLinkClick,
            ),
        style =
            bodyStyle().copy(
                fontSize = size,
                lineHeight = size * 1.45f,
                fontWeight = FontWeight.Bold,
            ),
    )
}

/** 正文段落 */
@Composable
private fun MarkdownParagraph(
    block: MarkdownBlock.Paragraph,
    onLinkClick: ((String) -> Unit)?,
) {
    Text(
        text =
            spansToAnnotatedString(
                spans = block.spans,
                linkColor = MaterialTheme.colorScheme.primary,
                codeColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onLinkClick = onLinkClick,
            ),
        style = bodyStyle(),
    )
}

/**
 * 代码块。
 *
 * ### 为什么代码块**不自动换行**
 * 代码是给眼睛对齐用的，自动换行会把缩进结构彻底破坏
 * （Python 的缩进、JSON 的层级都会看错）。横向滚动是代码块的常规做法。
 *
 * ### 为什么**不自动高亮**
 * 高亮要引语法高亮库（动辄几百 KB），而模型输出的代码语言标注常常不准
 * （`kotlin` / `js` / 干脆不标）。按标注猜一种语言来高亮，猜错比不高亮更糟。
 * 这里用等宽字体 + 浅色底，足够读。
 */
@Composable
private fun MarkdownCode(
    block: MarkdownBlock.Code,
    onCopyCode: ((String) -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(scheme.surfaceVariant.copy(alpha = 0.45f))
                .border(0.5.dp, scheme.outlineVariant, RoundedCornerShape(10.dp)),
    ) {
        // 顶栏：语言标识 + 复制按钮
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = PjmSpacing.Normal, end = PjmSpacing.Hair, top = PjmSpacing.Hair),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = block.language?.takeIf { it.isNotBlank() } ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            // 围栏**没闭合**时不显示复制按钮：复制出来的会是半截代码，
            // 而用户看不出它是半截 —— 这是比「没有按钮」更糟的结果。
            if (block.closed && onCopyCode != null) {
                PjmIconButton(
                    icon = LucideIconPack.actionCopy,
                    contentDescription = null,
                    onClick = { onCopyCode(block.code) },
                )
            }
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact),
        ) {
            Text(
                text = block.code,
                style =
                    bodyStyle().copy(
                        fontFamily = FontFamily.Monospace,
                        // 代码比正文小 3sp 是等宽字体的常规做法：
                        // 等宽字形在相同字号下看起来比正文更大，不加差会显得乱。
                        fontSize = chatSp(13f),
                        lineHeight = chatSp(19f),
                    ),
                color = scheme.onSurface,
            )
        }
    }
}

/** 列表 */
@Composable
private fun MarkdownList(
    block: MarkdownBlock.Bullet,
    onLinkClick: ((String) -> Unit)?,
    onCopyCode: ((String) -> Unit)?,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        block.items.forEachIndexed { index, item ->
            val marker =
                if (block.ordered) {
                    "${block.startNumber + index}."
                } else {
                    "•"
                }
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = marker,
                    // 序号与正文同字号：小一档会让「1.」贴着上方行，
                    // 而它对应的正文从第二行开始，读起来像两段。
                    style = bodyStyle(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(PjmSpacing.Panel),
                )
                Column(modifier = Modifier.weight(1f)) {
                    item.blocks.forEachIndexed { blockIndex, child ->
                        if (blockIndex > 0) Spacer(Modifier.height(BLOCK_GAP))
                        MarkdownBlockView(
                            block = child,
                            onLinkClick = onLinkClick,
                            onCopyCode = onCopyCode,
                        )
                    }
                }
            }
        }
    }
}

/** 引用：左侧一条竖线 + 缩进 */
@Composable
private fun MarkdownQuote(
    block: MarkdownBlock.Quote,
    onLinkClick: ((String) -> Unit)?,
    onCopyCode: ((String) -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier =
                Modifier
                    .width(3.dp)
                    .heightIn(min = 18.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(scheme.primary.copy(alpha = 0.45f)),
        )
        Column(modifier = Modifier.weight(1f).padding(start = PjmSpacing.Compact)) {
            block.blocks.forEachIndexed { index, child ->
                if (index > 0) Spacer(Modifier.height(BLOCK_GAP))
                MarkdownBlockView(
                    block = child,
                    onLinkClick = onLinkClick,
                    onCopyCode = onCopyCode,
                )
            }
        }
    }
}

/**
 * 行内片段 → [AnnotatedString]。
 *
 * 样式合并规则：
 *  - 粗体 + 斜体可以同时存在（`**_斜_粗_**`）；
 *  - 行内代码**不吃**粗体斜体 —— 代码的字体本身就是等宽，
 *    再叠粗体反而更难读；
 *  - 链接用主色 + 下划线。
 *
 * ### 链接为什么用 [LinkAnnotation.Clickable] 而不是 [LinkAnnotation.Url]
 * `Url` 会**直接打开**链接（用系统浏览器）。
 * 而模型输出的链接目标不可信 —— 可能是诱导点击的陌生站点。
 * 自动打开等于替用户做决定。`Clickable` 只把点击**交回来**，
 * 由调用方决定要不要打开、要不要先问用户。
 */
private fun spansToAnnotatedString(
    spans: List<MarkdownSpan>,
    linkColor: Color,
    codeColor: Color,
    onLinkClick: ((String) -> Unit)? = null,
): AnnotatedString =
    buildAnnotatedString {
        spans.forEach { span ->
            val start = length
            append(span.text)
            if (span.text.isEmpty()) return@forEach
            val end = length
            when {
                span.code ->
                    // 行内代码**不给背景色**。
                    //
                    // ### 为什么不是「等宽 + 淡色底」
                    // SpanStyle 的 `background` 只能**紧贴字形**铺一块矩形，
                    // 没有内边距、没有圆角。实测在中文长句里，一块紧贴文字的
                    // 淡蓝矩形看起来就是**文本被选中了**（像是用户自己划的选区），
                    // 而且它还会把行高撑得很怪。
                    //
                    // 改用「等宽 + 三级色」：等宽字体本身已经足够说明「这是代码」，
                    // 颜色再稍微偏离正文，读起来是代码而不是选区。
                    addStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            color = codeColor,
                        ),
                        start,
                        end,
                    )

                else -> {
                    if (span.bold) {
                        addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, end)
                    }
                    if (span.italic) {
                        addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, end)
                    }
                    val link = span.link
                    if (link != null) {
                        addStyle(
                            SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                            start,
                            end,
                        )
                        if (onLinkClick != null) {
                            addLink(
                                LinkAnnotation.Clickable(
                                    tag = LINK_TAG,
                                    styles = null,
                                    linkInteractionListener = { onLinkClick(link) },
                                ),
                                start,
                                end,
                            )
                        }
                    }
                }
            }
        }
    }

/** 链接标注的 tag */
private const val LINK_TAG = "pjm-link"
