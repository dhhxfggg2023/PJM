package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.ArrowUpDown
import com.composables.icons.lucide.Bookmark
import com.composables.icons.lucide.BookmarkCheck
import com.composables.icons.lucide.Headphones
import com.composables.icons.lucide.ListTodo
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Minus
import com.composables.icons.lucide.Moon
import com.composables.icons.lucide.Pause
import com.composables.icons.lucide.Play
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.Search
import com.composables.icons.lucide.SkipBack
import com.composables.icons.lucide.SkipForward
import com.composables.icons.lucide.SlidersHorizontal
import com.composables.icons.lucide.Sun
import com.composables.icons.lucide.X
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.reader.BookChapter
import com.dhhxfggg.pjm.domain.reader.BookDocument
import com.dhhxfggg.pjm.domain.reader.Paginator
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.TextActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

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
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CHROME_BG)
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PjmIconButton(
            icon = Lucide.ArrowLeft,
            contentDescription = stringResource(R.string.action_back),
            onClick = onBack,
            tint = Color.White,
        )
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.labelSmall,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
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
    }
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
    ttsActive: Boolean,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSeekCommit: (Float) -> Unit,
    onOpenToc: () -> Unit,
    onToggleTts: () -> Unit,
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
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            ) {
                Text(
                    text = seekPreviewLabel(draftProgress),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(CHROME_BG)
                    .navigationBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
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
                Box(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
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
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp),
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
                    icon = Lucide.Headphones,
                    label = stringResource(R.string.reader_bar_tts),
                    highlighted = ttsActive,
                    onClick = onToggleTts,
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
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(3.dp))
        Text(text = label, color = tint, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
internal fun ReaderTtsBar(
    playing: Boolean,
    snippet: String,
    speechRate: Float,
    sleepMinutes: Int,
    errorMessage: String?,
    onPrev: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onCycleSpeed: () -> Unit,
    onCycleSleep: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = CHROME_BG,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                text = errorMessage ?: snippet.ifBlank { stringResource(R.string.reader_tts_reading) },
                color = if (errorMessage != null) Color(0xFFFFB4AB) else Color.White.copy(alpha = 0.78f),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PjmIconButton(
                        icon = Lucide.SkipBack,
                        contentDescription = stringResource(R.string.reader_tts_prev),
                        onClick = onPrev,
                        tint = Color.White,
                        containerSize = 40.dp,
                    )
                    PjmIconButton(
                        icon = if (playing) Lucide.Pause else Lucide.Play,
                        contentDescription = stringResource(if (playing) R.string.reader_tts_pause else R.string.reader_tts_play),
                        onClick = onTogglePlay,
                        tint = Color(0xFF74C6FF),
                        containerSize = 44.dp,
                    )
                    PjmIconButton(
                        icon = Lucide.SkipForward,
                        contentDescription = stringResource(R.string.reader_tts_next),
                        onClick = onNext,
                        tint = Color.White,
                        containerSize = 40.dp,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TextActionButton(
                        text = String.format(Locale.US, "%.2g×", speechRate),
                        contentColor = Color.White,
                        onClick = onCycleSpeed,
                    )
                    TextActionButton(
                        text =
                            if (sleepMinutes > 0) {
                                stringResource(R.string.reader_tts_sleep_val, sleepMinutes)
                            } else {
                                stringResource(R.string.reader_tts_sleep_off)
                            },
                        contentColor = if (sleepMinutes > 0) Color(0xFF74C6FF) else Color.White.copy(alpha = 0.8f),
                        onClick = onCycleSleep,
                    )
                    PjmIconButton(
                        icon = Lucide.X,
                        contentDescription = stringResource(R.string.reader_tts_close),
                        onClick = onClose,
                        tint = Color.White.copy(alpha = 0.8f),
                        containerSize = 36.dp,
                        iconSize = 18.dp,
                    )
                }
            }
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
    paragraphs: List<String>,
    bookmarks: List<Int>,
    currentParagraph: Int,
    pageStarts: List<Int>,
    pageCount: Int,
    isVerticalMode: Boolean,
    displayIndexOf: (Int) -> Int = { it },
    onJumpToParagraph: (Int) -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        var tab by remember { mutableIntStateOf(0) }
        var filterQuery by remember { mutableStateOf("") }
        var reversed by remember { mutableStateOf(false) }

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
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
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
                                            iconSize = 16.dp,
                                        )
                                    }
                                } else {
                                    null
                                },
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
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
                                Spacer(Modifier.width(8.dp))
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
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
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
                                    .padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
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
                            Spacer(Modifier.width(8.dp))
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
}

private data class SearchHit(
    val paragraphIndex: Int,
    val chapterTitle: String?,
    val snippet: String,
    val matchStart: Int,
    val matchLength: Int,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderSearchSheet(
    book: BookDocument,
    onJumpToParagraph: (Int) -> Unit,
    onDismiss: () -> Unit,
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

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.reader_search_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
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
                                iconSize = 16.dp,
                            )
                        }
                    } else {
                        null
                    },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            when {
                searching -> {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                        PjmCircularProgress()
                    }
                }
                query.trim().isNotEmpty() && hits.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.reader_search_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                }
                hits.isNotEmpty() -> {
                    Text(
                        text = stringResource(R.string.reader_search_count, hits.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    val totalPara = book.paragraphs.size.coerceAtLeast(1)
                    val highlightColor = MaterialTheme.colorScheme.primary
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        items(hits, key = { it.paragraphIndex }) { hit ->
                            val pct = ((hit.paragraphIndex.toFloat() / totalPara) * 100f).toInt().coerceIn(0, 100)
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onJumpToParagraph(hit.paragraphIndex)
                                            onDismiss()
                                        }.padding(vertical = 10.dp, horizontal = 4.dp),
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
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "$pct%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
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
    paragraphSpacingDp: Int,
    marginDp: Int,
    themeIndex: Int,
    fontFamily: ReaderFontFamily,
    volumeKeyPaging: Boolean,
    keepScreenOn: Boolean,
    brightness: Float,
    indentEm: Int,
    pageTurnMode: PageTurnMode,
    tapTurnMode: TapTurnMode,
    onFontSize: (Float) -> Unit,
    onLineSpacing: (Float) -> Unit,
    onParagraphSpacing: (Int) -> Unit,
    onMargin: (Int) -> Unit,
    onTheme: (Int) -> Unit,
    onFontFamily: (ReaderFontFamily) -> Unit,
    onVolumeKeyPaging: (Boolean) -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    onBrightness: (Float) -> Unit,
    onIndent: (Int) -> Unit,
    onPageTurnMode: (PageTurnMode) -> Unit,
    onTapTurnMode: (TapTurnMode) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
        ) {
            Text(stringResource(R.string.reader_settings_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))

            // 亮度控制（< 0 表示跟随系统）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.reader_brightness),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.width(56.dp),
                )
                Box(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    PjmSlider(
                        value = if (brightness < 0f) 0.5f else brightness.coerceIn(0.05f, 1f),
                        valueRange = 0.05f..1f,
                        onValueChange = onBrightness,
                    )
                }
                PjmChip(
                    selected = brightness < 0f,
                    onClick = { onBrightness(if (brightness < 0f) 0.5f else -1f) },
                    label = stringResource(R.string.reader_brightness_system),
                )
            }
            Spacer(Modifier.height(8.dp))

            // 配色
            Text(
                stringResource(R.string.reader_colors),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                READER_THEMES.forEachIndexed { index, item ->
                    val selected = index == themeIndex
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier =
                                Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color(item.background))
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color =
                                            if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.outlineVariant
                                            },
                                        shape = CircleShape,
                                    ).clickable { onTheme(index) },
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(item.nameRes),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            // 字体
            Text(
                stringResource(R.string.reader_font_family),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReaderFontFamily.entries.forEach { font ->
                    PjmChip(
                        selected = font == fontFamily,
                        onClick = { onFontFamily(font) },
                        label = stringResource(font.labelRes),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            StepperRow(
                stringResource(R.string.reader_font_size),
                fontSize.toInt().toString(),
                { onFontSize((fontSize - 1f).coerceAtLeast(12f)) },
                { onFontSize((fontSize + 1f).coerceAtMost(32f)) },
            )
            StepperRow(
                stringResource(R.string.reader_line_height),
                String.format(Locale.US, "%.1f×", lineSpacing),
                { onLineSpacing(((lineSpacing * 10).toInt() - 1).coerceAtLeast(12) / 10f) },
                { onLineSpacing(((lineSpacing * 10).toInt() + 1).coerceAtMost(26) / 10f) },
            )
            StepperRow(
                stringResource(R.string.reader_paragraph_spacing),
                "${paragraphSpacingDp}dp",
                { onParagraphSpacing((paragraphSpacingDp - 2).coerceAtLeast(0)) },
                { onParagraphSpacing((paragraphSpacingDp + 2).coerceAtMost(24)) },
            )
            StepperRow(
                stringResource(R.string.reader_margins),
                "${marginDp}dp",
                { onMargin((marginDp - 2).coerceAtLeast(8)) },
                { onMargin((marginDp + 2).coerceAtMost(40)) },
            )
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PageTurnMode.entries.forEach { mode ->
                    PjmChip(
                        selected = mode == pageTurnMode,
                        onClick = { onPageTurnMode(mode) },
                        label = stringResource(mode.labelRes),
                    )
                }
            }
            if (pageTurnMode == PageTurnMode.Horizontal) {
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.reader_tap_mode),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TapTurnMode.entries.forEach { mode ->
                        PjmChip(
                            selected = mode == tapTurnMode,
                            onClick = { onTapTurnMode(mode) },
                            label = stringResource(mode.labelRes),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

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
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.reader_keep_screen_on),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                PjmSwitch(checked = keepScreenOn, onCheckedChange = onKeepScreenOn)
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
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(84.dp))
        Spacer(Modifier.weight(1f))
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
