package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.Bookmark
import com.composables.icons.lucide.BookmarkCheck
import com.composables.icons.lucide.ListTodo
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Minus
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.SlidersHorizontal
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.reader.BookChapter
import com.dhhxfggg.pjm.domain.reader.Paginator
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.TextActionButton
import java.util.Locale

// 阅读器的顶栏、目录面板与排版设置面板。
//
// 这些都是纯展示层：只接收状态与回调，不持有阅读进度。
// 主文件负责状态与分页，这里负责长相，两者分开后改样式不必碰排版。

@Composable
internal fun ReaderTopBar(
    title: String,
    subtitle: String?,
    bookmarked: Boolean,
    onBack: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenToc: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .statusBarsPadding()
                .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 返回是通用图标，不再加小字；其余功能按钮保留一行 10sp 小字。
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PjmIconButton(
                icon = Lucide.ArrowLeft,
                contentDescription = stringResource(R.string.action_back),
                onClick = onBack,
                // 顶栏压在黑色半透明浮层上，必须显式给白色：默认的 onSurfaceVariant 会糊进背景。
                tint = Color.White,
            )
        }
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            // 标题与副标题必须显式排布：中文字形比西文高，靠 Text 默认行高时
            // 两行会贴到一起（标题压在副标题上，看起来像两个字符串糊成一团）。
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                // 显式行高：保证行盒高度不低于字号，避免字形上下超出被下一行遮住
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.65f),
                    style = MaterialTheme.typography.labelSmall,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PjmIconButton(
                icon = Lucide.ListTodo,
                contentDescription = stringResource(R.string.reader_cd_toc),
                onClick = onOpenToc,
                tint = Color.White,
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PjmIconButton(
                icon = Lucide.SlidersHorizontal,
                contentDescription = stringResource(R.string.reader_cd_settings),
                onClick = onOpenSettings,
                tint = Color.White,
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PjmIconButton(
                icon = if (bookmarked) Lucide.BookmarkCheck else Lucide.Bookmark,
                contentDescription =
                    stringResource(
                        if (bookmarked) R.string.reader_remove_bookmark else R.string.reader_add_bookmark,
                    ),
                onClick = onToggleBookmark,
                // 已收藏用金色而非统一的中性色：这是状态反馈，不是「又一个工具按钮」。
                tint = if (bookmarked) Color(0xFFF2C14E) else Color.White,
            )
        }
    }
}

@Composable
internal fun ReaderLoading(
    text: String,
    color: Color,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PjmCircularProgress(color = color)
            Spacer(Modifier.height(12.dp))
            Text(text = text, color = color.copy(alpha = 0.7f), fontSize = 12.sp)
        }
    }
}

/**
 * 居中的提示文字。
 *
 * @param actionText 可选的行动按钮文案（例如「用其它应用打开」）。
 *   加载失败时给一个能改变局面的动作，比只说一句「打不开」有用 ——
 *   用户下一步该做什么，不该由他自己猜。
 */
@Composable
internal fun ReaderMessage(
    text: String,
    color: Color,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp),
        ) {
            Text(
                text = text,
                color = color.copy(alpha = 0.75f),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
            if (actionText != null && onAction != null) {
                Spacer(Modifier.height(12.dp))
                // 阅读器有自己的配色（纸黄/护眼/夜间…），不跟主题走，
                // 所以前景色显式给阅读器当前的文字色。
                TextActionButton(
                    text = actionText,
                    onClick = onAction,
                    contentColor = color,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderTocSheet(
    chapters: List<BookChapter>,
    bookmarks: List<Int>,
    currentParagraph: Int,
    pageStarts: List<Int>,
    pageCount: Int,
    onJumpToParagraph: (Int) -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        var tab by remember { mutableIntStateOf(0) }
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SheetTab(
                    label = stringResource(R.string.reader_toc_title, chapters.size),
                    selected = tab == 0,
                    modifier = Modifier.weight(1f),
                ) { tab = 0 }
                SheetTab(
                    label = stringResource(R.string.reader_bookmarks_count, bookmarks.size),
                    selected = tab == 1,
                    modifier = Modifier.weight(1f),
                ) { tab = 1 }
            }
            if (tab == 0) {
                if (chapters.isEmpty()) {
                    Text(
                        text = stringResource(R.string.reader_no_chapters),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                } else {
                    val keys = remember(chapters) { uniqueKeys(chapters.map { it.startParagraph.toString() }) }
                    // 当前章只在列表外算一次（写在 item 里会 O(n²)）
                    val currentChapter by remember(chapters, currentParagraph) {
                        derivedStateOf {
                            chapters.indexOfLast { it.startParagraph <= currentParagraph }.coerceAtLeast(-1)
                        }
                    }
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                        items(chapters.size, key = { keys[it] }) { index ->
                            val chapter = chapters[index]
                            val isCurrent = index == currentChapter
                            Text(
                                text = chapter.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(
                                            if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent,
                                        )
                                        // 卷/部一级（level 0）多缩进一点，目录层次一眼能看出来
                                        .padding(start = (16 + chapter.level * 8).dp, end = 20.dp, top = 12.dp, bottom = 12.dp)
                                        .clickable { onJumpToParagraph(chapter.startParagraph) },
                            )
                        }
                    }
                }
            } else if (bookmarks.isEmpty()) {
                Text(
                    text = stringResource(R.string.reader_bookmarks_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                    // bookmarks 是段落下标（不随字号变）；显示时换算成「第几页 + 百分比」
                    items(bookmarks, key = { it }) { paragraph ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 20.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val page = Paginator.pageOf(pageStarts, paragraph)
                            // 「跳到这一页」是弱化的文本动作，走弱化档；
                            // weight 直接交给组件，让整行左半侧都可点。
                            TextActionButton(
                                text =
                                    stringResource(R.string.reader_page_label, page + 1) +
                                        "  ·  " + percentOf(page, pageCount) + "%",
                                onClick = { onJumpToParagraph(paragraph) },
                                modifier = Modifier.weight(1f),
                            )
                            // 删除书签是可撤销的破坏性操作：走危险档（淡红底 + 红字），
                            // 裸 TextButton 只有红字、没有底色，在一列页码里几乎看不出是操作
                            DangerActionButton(
                                text = stringResource(R.string.action_delete),
                                onClick = { onToggleBookmark(paragraph) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SheetTab(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderSettingsSheet(
    fontSize: Float,
    lineSpacing: Float,
    marginDp: Int,
    themeIndex: Int,
    volumeKeyPaging: Boolean,
    indentEm: Int,
    pageTurnMode: PageTurnMode,
    onFontSize: (Float) -> Unit,
    onLineSpacing: (Float) -> Unit,
    onMargin: (Int) -> Unit,
    onTheme: (Int) -> Unit,
    onVolumeKeyPaging: (Boolean) -> Unit,
    onIndent: (Int) -> Unit,
    onPageTurnMode: (PageTurnMode) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text(stringResource(R.string.reader_settings_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            StepperRow(
                stringResource(R.string.reader_font_size),
                fontSize.toInt().toString(),
                { onFontSize((fontSize - 1f).coerceAtLeast(14f)) },
                { onFontSize((fontSize + 1f).coerceAtMost(30f)) },
            )
            StepperRow(
                stringResource(R.string.reader_line_height),
                String.format(Locale.US, "%.1f×", lineSpacing),
                { onLineSpacing((lineSpacing - 0.1f).coerceAtLeast(1.2f)) },
                { onLineSpacing((lineSpacing + 0.1f).coerceAtMost(2.6f)) },
            )
            StepperRow(
                stringResource(R.string.reader_margins),
                marginDp.toString(),
                { onMargin((marginDp - 2).coerceAtLeast(8)) },
                { onMargin((marginDp + 2).coerceAtMost(40)) },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.reader_colors),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                READER_THEMES.forEachIndexed { index, item ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(Color(item.background))
                                    .clickable { onTheme(index) },
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(item.nameRes),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (index == themeIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            // 音量键翻页开关（#206）：默认开；关掉后阅读时仍能调节系统音量
            //
            // 这里用 PjmSwitch 而不是 SettingsSwitch：后者是「图标 + 标题 + 描述」的整行设置项，
            // 而本行已经自带左侧文字标签，套进去会变成行中行、多出一个图标块。
            // PjmSwitch 正是为这种「列表行尾的内嵌开关」抽出的配色实现，开关外观仍然是统一的那一套。
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.reader_volume_key_paging),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                PjmSwitch(checked = volumeKeyPaging, onCheckedChange = onVolumeKeyPaging)
            }
            Spacer(Modifier.height(8.dp))
            // 首行缩进：中文小说默认两字，0 为顶格（代码/日志更适合顶格）
            StepperRow(
                stringResource(R.string.reader_paragraph_indent),
                if (indentEm <= 0) stringResource(R.string.reader_indent_none) else stringResource(R.string.reader_indent_value, indentEm),
                { onIndent((indentEm - 1).coerceAtLeast(0)) },
                { onIndent((indentEm + 1).coerceAtMost(4)) },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.reader_page_turn),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            // 三档翻页做成一行 chip：选项少、互斥，比下拉更直观
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PageTurnMode.entries.forEach { mode ->
                    PjmChip(
                        selected = mode == pageTurnMode,
                        onClick = { onPageTurnMode(mode) },
                        label = stringResource(mode.labelRes),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            TextActionButton(
                text = stringResource(R.string.reader_reset_layout),
                onClick = onReset,
            )
        }
    }
}

@Composable
internal fun StepperRow(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(72.dp))
        Spacer(Modifier.weight(1f))
        // 步进器的 −/+ 用图标按钮而不是「−」「+」字形：字形随字体基线偏移、读屏也拿不到可读名。
        // 与设置页的 SettingsStepper 同一套图标与无障碍文案（cd_decrease / cd_increase）。
        PjmIconButton(icon = Lucide.Minus, contentDescription = stringResource(R.string.cd_decrease), onClick = onMinus)
        Text(
            text = valueText,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.width(60.dp),
            textAlign = TextAlign.Center,
        )
        PjmIconButton(icon = Lucide.Plus, contentDescription = stringResource(R.string.cd_increase), onClick = onPlus)
    }
}
