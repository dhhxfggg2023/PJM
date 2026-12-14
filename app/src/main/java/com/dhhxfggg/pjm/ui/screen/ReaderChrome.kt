package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.ArrowUpDown
import com.composables.icons.lucide.Bookmark
import com.composables.icons.lucide.BookmarkCheck
import com.composables.icons.lucide.ListTodo
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Moon
import com.composables.icons.lucide.Search
import com.composables.icons.lucide.SlidersHorizontal
import com.composables.icons.lucide.Sun
import com.composables.icons.lucide.X
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.reader.BookChapter
import com.dhhxfggg.pjm.domain.reader.BookDocument
import com.dhhxfggg.pjm.domain.reader.Paginator
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmSegmented
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PjmTopBar
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val CHROME_BG = Color(0xEB14161A)

@Composable
internal fun ReaderTopBar(
    title: String,
    subtitle: String?,
    bookmarked: Boolean,
    onBack: () -> Unit,
    onOpenSearch: () -> Unit,
    onToggleBookmark: () -> Unit,
) {
    // 结构与内缩交给统一的 PjmTopBar；颜色**暂时保持原样**。
    // 下一步单独一批把它换成主题派生色（半透明 surface），
    // 那时再截图对比阅读器与主应用的顶部是否同一族。
    PjmTopBar(
        title = title,
        subtitle = subtitle,
        onBack = onBack,
        containerColor = CHROME_BG,
        contentColor = Color.White,
        actions = {
            PjmIconButton(
                icon = Lucide.Search,
                contentDescription = stringResource(R.string.reader_search_title),
                onClick = onOpenSearch,
                tint = Color.White,
            )
            PjmIconButton(
                icon = if (bookmarked) Lucide.BookmarkCheck else Lucide.Bookmark,
                contentDescription =
                    stringResource(
                        if (bookmarked) R.string.reader_remove_bookmark else R.string.reader_add_bookmark,
                    ),
                onClick = onToggleBookmark,
                tint = if (bookmarked) Color(0xFFF2C14E) else Color.White,
            )
        },
    )
}

@Composable
internal fun ReaderBottomBar(
    progress: Float,
    progressDetail: String,
    seekPreviewLabel: (Float) -> String,
    hasChapters: Boolean,
    canPrevChapter: Boolean,
    canNextChapter: Boolean,
    isDarkTheme: Boolean,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSeekCommit: (Float) -> Unit,
    onOpenToc: () -> Unit,
    onToggleDayNight: () -> Unit,
    onOpenSettings: () -> Unit,
    onInteracting: (Boolean) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var draftProgress by remember(progress) { mutableFloatStateOf(progress.coerceIn(0f, 1f)) }
    val shownProgress = if (dragging) draftProgress else progress.coerceIn(0f, 1f)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (dragging) {
            Surface(
                color = CHROME_BG,
                shape = AppShapes.item,
                modifier = Modifier.padding(horizontal = PjmSpacing.Panel, vertical = PjmSpacing.Small),
            ) {
                Text(
                    text = seekPreviewLabel(draftProgress),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Roomy, vertical = PjmSpacing.Small),
                )
            }
        }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(CHROME_BG)
                    .navigationBarsPadding()
                    .padding(horizontal = PjmSpacing.Compact, vertical = PjmSpacing.Tight),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextActionButton(
                    text = stringResource(R.string.reader_prev_chapter),
                    enabled = hasChapters && canPrevChapter,
                    contentColor = Color.White,
                    onClick = onPrevChapter,
                )
                Box(modifier = Modifier.weight(1f).padding(horizontal = PjmSpacing.Hair)) {
                    PjmSlider(
                        value = shownProgress,
                        onValueChange = { next ->
                            if (!dragging) {
                                dragging = true
                                onInteracting(true)
                            }
                            draftProgress = next
                        },
                        onValueChangeFinished = {
                            dragging = false
                            onInteracting(false)
                            onSeekCommit(draftProgress)
                        },
                    )
                }
                TextActionButton(
                    text = stringResource(R.string.reader_next_chapter),
                    enabled = hasChapters && canNextChapter,
                    contentColor = Color.White,
                    onClick = onNextChapter,
                )
            }
            Text(
                text = progressDetail,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 11.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = PjmSpacing.Hair),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChromeActionItem(
                    icon = Lucide.ListTodo,
                    label = stringResource(R.string.reader_bar_toc),
                    onClick = onOpenToc,
                )
                ChromeActionItem(
                    icon = if (isDarkTheme) Lucide.Sun else Lucide.Moon,
                    label = stringResource(if (isDarkTheme) R.string.reader_bar_day else R.string.reader_bar_night),
                    onClick = onToggleDayNight,
                )
                ChromeActionItem(
                    icon = Lucide.SlidersHorizontal,
                    label = stringResource(R.string.reader_bar_settings),
                    onClick = onOpenSettings,
                )
            }
        }
    }
}

@Composable
private fun ChromeActionItem(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (highlighted) Color(0xFF74C6FF) else Color.White
    Column(
        modifier =
            Modifier
                .clip(AppShapes.chip)
                .clickable(onClick = onClick)
                .padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(3.dp))
        Text(text = label, color = tint, fontSize = 11.sp, maxLines = 1)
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
            Spacer(Modifier.height(PjmSpacing.Normal))
            Text(text = text, color = color.copy(alpha = 0.7f), fontSize = 12.sp)
        }
    }
}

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
                Spacer(Modifier.height(PjmSpacing.Normal))
                TextActionButton(
                    text = actionText,
                    onClick = onAction,
                    contentColor = color,
                )
            }
        }
    }
}

@Composable
internal fun ReaderTocPage(
    chapters: List<BookChapter>,
    paragraphs: List<String>,
    bookmarks: List<Int>,
    currentParagraph: Int,
    pageStarts: List<Int>,
    pageCount: Int,
    isVerticalMode: Boolean,
    displayIndexOf: (Int) -> Int = { it },
    onJumpToParagraph: (Int) -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onBack: () -> Unit,
) {
    // 整页不透明底：这是阅读器里的一页，不是浮在正文上的弹层。
    // 透明的后果非常具体 —— 底下的正文透上来，目录文字和正文叠在一起读不了。
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        PjmTopBar(
            title = stringResource(R.string.reader_toc_entry),
            onBack = onBack,
        )
        TocPageBody(
            chapters = chapters,
            paragraphs = paragraphs,
            bookmarks = bookmarks,
            currentParagraph = currentParagraph,
            pageStarts = pageStarts,
            pageCount = pageCount,
            isVerticalMode = isVerticalMode,
            displayIndexOf = displayIndexOf,
            onJumpToParagraph = onJumpToParagraph,
            onToggleBookmark = onToggleBookmark,
        )
    }
}

/**
 * 目录 / 书签两页的内容。
 *
 * 从原来的 [ReaderTocPage] 拆出来只为让「整页外壳」与「内容」各管一件事：
 * 外壳负责返回、标题与底色；内容只管两个列表。
 */
@Composable
private fun TocPageBody(
    chapters: List<BookChapter>,
    paragraphs: List<String>,
    bookmarks: List<Int>,
    currentParagraph: Int,
    pageStarts: List<Int>,
    pageCount: Int,
    isVerticalMode: Boolean,
    displayIndexOf: (Int) -> Int,
    onJumpToParagraph: (Int) -> Unit,
    onToggleBookmark: (Int) -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    var filterQuery by remember { mutableStateOf("") }
    var reversed by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().padding(bottom = PjmSpacing.Panel)) {
        PjmSegmented(
            options =
                listOf(
                    stringResource(R.string.reader_toc_title, chapters.size),
                    stringResource(R.string.reader_bookmarks_count, bookmarks.size),
                ),
            selectedIndex = tab,
            onSelect = { tab = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small),
        )
        if (tab == 0) {
            if (chapters.isEmpty()) {
                Text(
                    text = stringResource(R.string.reader_no_chapters),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.ScreenGutter),
                )
            } else {
                val currentChapter by remember(chapters, currentParagraph) {
                    derivedStateOf {
                        chapters.indexOfLast { it.startParagraph <= currentParagraph }.coerceAtLeast(-1)
                    }
                }
                val filteredChapters by remember(chapters, filterQuery, reversed) {
                    derivedStateOf {
                        val q = filterQuery.trim()
                        val indexed =
                            chapters.mapIndexedNotNull { idx, ch ->
                                if (q.isEmpty() || ch.title.contains(q, ignoreCase = true)) idx to ch else null
                            }
                        if (reversed) indexed.reversed() else indexed
                    }
                }
                val listState = rememberLazyListState()
                LaunchedEffect(chapters, currentChapter, tab) {
                    if (tab == 0 && filterQuery.isEmpty() && !reversed && currentChapter >= 0) {
                        listState.scrollToItem((currentChapter - 2).coerceAtLeast(0))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PjmTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        placeholder = stringResource(R.string.reader_toc_filter_hint),
                        leadingIcon = { Icon(Lucide.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        trailingIcon =
                            if (filterQuery.isNotEmpty()) {
                                {
                                    PjmIconButton(
                                        icon = Lucide.X,
                                        contentDescription = stringResource(R.string.action_clear),
                                        onClick = { filterQuery = "" },
                                        containerSize = 36.dp,
                                        iconSize = PjmIconSize.Text,
                                    )
                                }
                            } else {
                                null
                            },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(PjmSpacing.Tight))
                    PjmIconButton(
                        icon = Lucide.ArrowUpDown,
                        contentDescription = stringResource(R.string.reader_toc_reverse),
                        onClick = { reversed = !reversed },
                        tint = if (reversed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val totalPara = paragraphs.size.coerceAtLeast(1)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                ) {
                    items(filteredChapters, key = { (idx, ch) -> "$idx-${ch.startParagraph}" }) { (origIdx, chapter) ->
                        val isCurrent = origIdx == currentChapter
                        val pct = ((chapter.startParagraph.toFloat() / totalPara) * 100f).toInt().coerceIn(0, 100)
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent,
                                    ).clickable { onJumpToParagraph(chapter.startParagraph) }
                                    .padding(
                                        start = (16 + chapter.level * 10).dp,
                                        end = 18.dp,
                                        top = 12.dp,
                                        bottom = 12.dp,
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = chapter.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(PjmSpacing.Small))
                            Text(
                                text = "$pct%",
                                style = MaterialTheme.typography.labelSmall,
                                color =
                                    if (isCurrent) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    },
                            )
                        }
                        PjmDivider(strength = com.dhhxfggg.pjm.ui.component.PjmDividerStrength.Subtle)
                    }
                }
            }
        } else if (bookmarks.isEmpty()) {
            Text(
                text = stringResource(R.string.reader_bookmarks_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.ScreenGutter),
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                items(bookmarks, key = { it }) { paragraph ->
                    val snippet = paragraphs.getOrNull(paragraph)?.trim().orEmpty()
                    val locationText =
                        if (isVerticalMode) {
                            percentOf(paragraph, paragraphs.size.coerceAtLeast(1)).toString() + "%"
                        } else {
                            val page = Paginator.pageOf(pageStarts, displayIndexOf(paragraph))
                            stringResource(R.string.reader_page_label, page + 1) + " · " + percentOf(page, pageCount) + "%"
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToParagraph(paragraph) }
                                .padding(start = PjmSpacing.Large, end = PjmSpacing.Normal, top = PjmSpacing.Compact, bottom = PjmSpacing.Compact),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            if (snippet.isNotEmpty()) {
                                Text(
                                    text = snippet,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(3.dp))
                            }
                            Text(
                                text = locationText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.width(PjmSpacing.Small))
                        DangerActionButton(
                            text = stringResource(R.string.action_delete),
                            onClick = { onToggleBookmark(paragraph) },
                        )
                    }
                    PjmDivider(strength = com.dhhxfggg.pjm.ui.component.PjmDividerStrength.Subtle)
                }
            }
        }
    }
}

private data class SearchHit(
    val paragraphIndex: Int,
    val chapterTitle: String?,
    val snippet: String,
    val matchStart: Int,
    val matchLength: Int,
)

@Composable
internal fun ReaderSearchPage(
    book: BookDocument,
    onJumpToParagraph: (Int) -> Unit,
    onBack: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var hits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }

    LaunchedEffect(query, book) {
        val q = query.trim()
        if (q.isEmpty()) {
            hits = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(220)
        val result =
            withContext(Dispatchers.Default) {
                val out = ArrayList<SearchHit>()
                val limit = 200
                for (i in book.paragraphs.indices) {
                    val p = book.paragraphs[i]
                    val idx = p.indexOf(q, ignoreCase = true)
                    if (idx >= 0) {
                        val winStart = (idx - 22).coerceAtLeast(0)
                        val winEnd = (idx + q.length + 38).coerceAtMost(p.length)
                        val prefix = if (winStart > 0) "…" else ""
                        val suffix = if (winEnd < p.length) "…" else ""
                        val snippet = prefix + p.substring(winStart, winEnd) + suffix
                        val chIdx = book.chapterIndexAt(i)
                        val chTitle = book.chapters.getOrNull(chIdx)?.title
                        out.add(
                            SearchHit(
                                paragraphIndex = i,
                                chapterTitle = chTitle,
                                snippet = snippet,
                                matchStart = prefix.length + (idx - winStart),
                                matchLength = q.length,
                            ),
                        )
                        if (out.size >= limit) break
                    }
                }
                out
            }
        hits = result
        searching = false
    }

    // 整页（不是浮层）：搜索要铺满屏来列结果，浮层里只能滚几百 dp。
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        PjmTopBar(title = stringResource(R.string.reader_search_title), onBack = onBack)
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.ScreenGutter).padding(bottom = PjmSpacing.Panel)) {
            Spacer(Modifier.height(PjmSpacing.Compact))
            PjmTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.reader_search_hint),
                leadingIcon = { Icon(Lucide.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon =
                    if (query.isNotEmpty()) {
                        {
                            PjmIconButton(
                                icon = Lucide.X,
                                contentDescription = stringResource(R.string.action_clear),
                                onClick = { query = "" },
                                containerSize = 36.dp,
                                iconSize = PjmIconSize.Text,
                            )
                        }
                    } else {
                        null
                    },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(PjmSpacing.Small))
            when {
                searching -> {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Panel), contentAlignment = Alignment.Center) {
                        PjmCircularProgress()
                    }
                }
                query.trim().isNotEmpty() && hits.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.reader_search_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = PjmSpacing.Large),
                    )
                }
                hits.isNotEmpty() -> {
                    Text(
                        text = stringResource(R.string.reader_search_count, hits.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = PjmSpacing.Tight),
                    )
                    val totalPara = book.paragraphs.size.coerceAtLeast(1)
                    val highlightColor = MaterialTheme.colorScheme.primary
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(hits, key = { it.paragraphIndex }) { hit ->
                            val pct = ((hit.paragraphIndex.toFloat() / totalPara) * 100f).toInt().coerceIn(0, 100)
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onJumpToParagraph(hit.paragraphIndex)
                                            onBack()
                                        }.padding(vertical = PjmSpacing.Compact, horizontal = PjmSpacing.Hair),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = hit.chapterTitle ?: stringResource(R.string.reader_search_body),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(PjmSpacing.Small))
                                    Text(
                                        text = "$pct%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.height(PjmSpacing.Hair))
                                val annotated =
                                    buildAnnotatedString {
                                        val s = hit.snippet
                                        val start = hit.matchStart.coerceIn(0, s.length)
                                        val end = (start + hit.matchLength).coerceIn(start, s.length)
                                        append(s.substring(0, start))
                                        withStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.Bold)) {
                                            append(s.substring(start, end))
                                        }
                                        append(s.substring(end))
                                    }
                                Text(
                                    text = annotated,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            PjmDivider(strength = com.dhhxfggg.pjm.ui.component.PjmDividerStrength.Subtle)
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
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = PjmSpacing.Compact)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
