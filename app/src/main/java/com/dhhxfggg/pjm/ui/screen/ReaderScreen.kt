package com.dhhxfggg.pjm.ui.screen

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.reader.BookDocument
import com.dhhxfggg.pjm.domain.reader.BookLoadFailure
import com.dhhxfggg.pjm.domain.reader.BookLoadResult
import com.dhhxfggg.pjm.domain.reader.BookLoader
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private const val POSITION_SAVE_DEBOUNCE_MS = 400L
private const val LAYOUT_DEBOUNCE_MS = 150L
private const val INITIAL_CHROME_HIDE_DELAY_MS = 2200L
private val READER_TOP_BAR_HEIGHT = 52.dp
private const val TAG_READER = "Reader"

private const val PREF_FONT_SIZE = "font_size"
private const val PREF_LINE_SPACING = "line_spacing"
private const val PREF_PARAGRAPH_SPACING = "paragraph_spacing_dp"
private const val PREF_MARGIN_DP = "margin_dp"
private const val PREF_THEME_INDEX = "theme_index"
private const val PREF_LAST_LIGHT_THEME = "last_light_theme"
private const val PREF_LAST_DARK_THEME = "last_dark_theme"
private const val PREF_FONT_FAMILY = "font_family"
private const val PREF_VOLUME_KEY_PAGING = "volume_key_paging"
private const val PREF_PAGE_TURN = "page_turn_mode"
private const val PREF_TAP_TURN = "tap_turn_mode"
private const val PREF_INDENT = "paragraph_indent_em"
private const val PREF_KEEP_SCREEN_ON = "keep_screen_on"
private const val PREF_BRIGHTNESS = "reader_brightness"

@Suppress("WrongConstant")
@Composable
fun ReaderScreen(
    file: File,
    title: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val prefs = remember { context.getSharedPreferences("pjm_reader", Context.MODE_PRIVATE) }
    val fileKey = remember(file.absolutePath) { readerFileKey(file.absolutePath) }
    val positionKey = remember(fileKey) { "page_" + fileKey }
    val paraKey = remember(fileKey) { "para_" + fileKey }
    val bookmarkKey = remember(fileKey) { "bm2_" + fileKey }

    var book by remember(file.absolutePath) { mutableStateOf<BookDocument?>(null) }
    var loadFailure by remember(file.absolutePath) { mutableStateOf<BookLoadFailure?>(null) }
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    var viewportWidthPx by remember { mutableIntStateOf(0) }

    var layout by remember(file.absolutePath) { mutableStateOf<PaginatedLayout?>(null) }
    var anchorRequest by remember(file.absolutePath) { mutableStateOf<Int?>(null) }
    var anchorGeneration by remember(file.absolutePath) { mutableIntStateOf(0) }

    val lineCache = remember { ReaderLineCache() }
    val textMeasurer = rememberTextMeasurer()

    var fontSize by remember { mutableFloatStateOf(prefs.getFloat(PREF_FONT_SIZE, 18f)) }
    var lineSpacing by remember { mutableFloatStateOf(prefs.getFloat(PREF_LINE_SPACING, 1.8f)) }
    var paragraphSpacingDp by remember { mutableIntStateOf(prefs.getInt(PREF_PARAGRAPH_SPACING, 8)) }
    var marginDp by remember { mutableIntStateOf(prefs.getInt(PREF_MARGIN_DP, 18)) }
    var themeIndex by remember { mutableIntStateOf(prefs.getInt(PREF_THEME_INDEX, 0)) }
    var fontFamily by remember { mutableStateOf(ReaderFontFamily.fromName(prefs.getString(PREF_FONT_FAMILY, null))) }
    var volumeKeyPaging by remember { mutableStateOf(prefs.getBoolean(PREF_VOLUME_KEY_PAGING, true)) }
    var keepScreenOn by remember { mutableStateOf(prefs.getBoolean(PREF_KEEP_SCREEN_ON, false)) }
    var brightness by remember { mutableFloatStateOf(prefs.getFloat(PREF_BRIGHTNESS, -1f)) }
    var pageTurnMode by remember { mutableStateOf(PageTurnMode.fromName(prefs.getString(PREF_PAGE_TURN, null))) }
    var tapTurnMode by remember { mutableStateOf(TapTurnMode.fromName(prefs.getString(PREF_TAP_TURN, null))) }
    var indentEm by remember { mutableIntStateOf(prefs.getInt(PREF_INDENT, 2)) }

    var showChrome by remember { mutableStateOf(true) }
    var autoHidePending by remember(file.absolutePath) { mutableStateOf(true) }
    var userInteractingChrome by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    val selectionActive = remember { mutableStateOf(false) }
    val textToolbar = LocalTextToolbar.current
    var bookmarks by remember(file.absolutePath) {
        mutableStateOf(
            prefs
                .getStringSet(bookmarkKey, emptySet())
                .orEmpty()
                .mapNotNull { it.toIntOrNull() }
                .toSet(),
        )
    }

    fun toggleBookmark(paragraph: Int) {
        bookmarks = if (paragraph in bookmarks) bookmarks - paragraph else bookmarks + paragraph
        prefs.edit { putStringSet(bookmarkKey, bookmarks.map { it.toString() }.toSet()) }
    }

    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val pagerState = rememberPagerState(0) { (layout?.pageCount ?: 1).coerceAtLeast(1) }
    val lazyListState = rememberLazyListState()
    val theme = READER_THEMES[themeIndex.coerceIn(0, READER_THEMES.size - 1)]
    val topInsetDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    // 窗口亮度与屏幕常亮：退出阅读器时恢复原状
    DisposableEffect(keepScreenOn, brightness) {
        view.keepScreenOn = keepScreenOn
        val window = context.findActivity()?.window
        if (window != null) {
            val lp = window.attributes
            lp.screenBrightness = if (brightness < 0f) -1f else brightness.coerceIn(0.05f, 1f)
            window.attributes = lp
        }
        onDispose {
            view.keepScreenOn = false
            val w = context.findActivity()?.window
            if (w != null) {
                val lp = w.attributes
                lp.screenBrightness = -1f
                w.attributes = lp
            }
        }
    }

    val currentParagraph by remember(layout, pagerState, pageTurnMode, lazyListState) {
        derivedStateOf {
            val active = layout ?: return@derivedStateOf 0
            val display =
                if (pageTurnMode == PageTurnMode.Vertical) {
                    lazyListState.firstVisibleItemIndex
                } else {
                    active.starts.getOrNull(pagerState.currentPage) ?: 0
                }
            active.sourceOfDisplay.getOrNull(display) ?: display
        }
    }

    val displayIndexOfIn: (PaginatedLayout, Int) -> Int = { active, source ->
        val idx = active.sourceOfDisplay.indexOfFirst { it >= source }
        if (idx >= 0) idx else active.displayParagraphs.lastIndex.coerceAtLeast(0)
    }

    val jumpToSourceParagraph: (Int) -> Unit = { rawSource ->
        val doc = book
        val active = layout
        if (doc != null && active != null) {
            val target = rawSource.coerceIn(0, doc.paragraphs.lastIndex.coerceAtLeast(0))
            if (pageTurnMode == PageTurnMode.Vertical) {
                scope.launch { lazyListState.scrollToItem(target) }
            } else if (!active.isFullBook &&
                (
                    active.sourceOfDisplay.isEmpty() ||
                        target < active.sourceOfDisplay.first() ||
                        target > active.sourceOfDisplay.last()
                )
            ) {
                anchorRequest = target
                anchorGeneration++
            } else {
                val display = displayIndexOfIn(active, target)
                scope.launch { pagerState.scrollToPage(paragraphToPage(active.starts, display)) }
            }
        }
    }

    // TTS 听书控制器
    val ttsController =
        remember(file.absolutePath) {
            ReaderTtsController(context) { spokenParagraph ->
                val active = layout
                if (active != null && book != null) {
                    if (pageTurnMode == PageTurnMode.Vertical) {
                        val firstVis = lazyListState.firstVisibleItemIndex
                        val lastVis =
                            lazyListState.layoutInfo.visibleItemsInfo
                                .lastOrNull()
                                ?.index ?: firstVis
                        if (spokenParagraph !in firstVis..lastVis) {
                            scope.launch { lazyListState.animateScrollToItem(spokenParagraph) }
                        }
                    } else if (!active.isFullBook &&
                        (
                            active.sourceOfDisplay.isEmpty() ||
                                spokenParagraph < active.sourceOfDisplay.first() ||
                                spokenParagraph > active.sourceOfDisplay.last()
                        )
                    ) {
                        anchorRequest = spokenParagraph
                        anchorGeneration++
                    } else {
                        val page = paragraphToPage(active.starts, displayIndexOfIn(active, spokenParagraph))
                        if (page != pagerState.currentPage) {
                            scope.launch { pagerState.animateScrollToPage(page) }
                        }
                    }
                }
            }
        }
    DisposableEffect(ttsController) {
        onDispose { ttsController.release() }
    }
    LaunchedEffect(ttsController.sleepMinutes, ttsController.playing) {
        val mins = ttsController.sleepMinutes
        if (mins > 0 && ttsController.playing) {
            delay(mins * 60_000L)
            ttsController.onSleepTimerExpired()
        }
    }

    // 1) 加载书籍并解析章节
    LaunchedEffect(file.absolutePath) {
        cleanStalePageCaches(context)
        val loaded = withContext(Dispatchers.IO) { BookLoader.loadWithReason(file) }
        when (loaded) {
            is BookLoadResult.Success -> {
                val doc = loaded.book
                val savedPara = prefs.getInt(paraKey, -1)
                val savedRatio = prefs.getFloat(positionKey + "_ratio", -1f)
                val initialPara =
                    when {
                        savedPara in doc.paragraphs.indices -> savedPara
                        savedRatio in 0f..1f -> (savedRatio * doc.paragraphs.lastIndex.coerceAtLeast(0)).toInt()
                        else -> 0
                    }
                anchorRequest = initialPara
                book = doc
                loadFailure = null
                ttsController.bindBook(doc.paragraphs)
            }
            is BookLoadResult.Failure -> {
                book = null
                loadFailure = loaded.reason
            }
        }
    }

    val currentBook = book
    val headingIndices = remember(currentBook) { currentBook?.let { detectHeadingIndices(it) }.orEmpty() }

    val baseBodyStyle =
        remember(fontSize, lineSpacing, fontFamily, theme) {
            TextStyle(
                fontSize = fontSize.sp,
                lineHeight = (fontSize * lineSpacing).sp,
                fontFamily = fontFamily.composeFont,
                color = Color(theme.foreground),
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            )
        }
    val bodyStyle =
        remember(baseBodyStyle, indentEm, fontSize) {
            if (indentEm <= 0) {
                baseBodyStyle
            } else {
                baseBodyStyle.copy(textIndent = TextIndent(firstLine = (indentEm * fontSize).sp))
            }
        }
    val headingStyle =
        remember(fontSize, fontFamily, theme) {
            TextStyle(
                fontSize = (fontSize + 4f).sp,
                lineHeight = ((fontSize + 4f) * 1.4f).sp,
                fontWeight = FontWeight.Bold,
                fontFamily = fontFamily.composeFont,
                color = Color(theme.foreground),
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            )
        }

    // 2) 分页：局部窗口瞬时发布 + 后台全书精确排版
    LaunchedEffect(
        currentBook,
        fontSize,
        lineSpacing,
        paragraphSpacingDp,
        marginDp,
        viewportWidthPx,
        viewportHeightPx,
        topInsetDp,
        indentEm,
        fontFamily,
        pageTurnMode,
        anchorGeneration,
    ) {
        val document = currentBook ?: return@LaunchedEffect
        if (viewportHeightPx <= 0 || viewportWidthPx <= 0) return@LaunchedEffect
        val paragraphs = document.paragraphs
        val anchor = (anchorRequest ?: currentParagraph).coerceIn(0, paragraphs.lastIndex.coerceAtLeast(0))

        if (pageTurnMode == PageTurnMode.Vertical) {
            val verticalLayout =
                PaginatedLayout(
                    starts = listOf(0),
                    sourceOfDisplay = IntArray(paragraphs.size) { it },
                    displayParagraphs = paragraphs,
                    displayIsHeading = BooleanArray(paragraphs.size) { it in headingIndices },
                    displayRanges = emptyList(),
                    isFullBook = true,
                )
            layout = verticalLayout
            anchorRequest = null
            withFrameNanos { }
            lazyListState.scrollToItem(anchor)
            return@LaunchedEffect
        }

        val measureWidth = (viewportWidthPx - with(density) { (marginDp * 2).dp.toPx() }).toInt().coerceAtLeast(1)
        val pageHeight =
            (
                viewportHeightPx.toFloat() -
                    with(density) { topInsetDp.toPx() } -
                    with(density) { READER_TOP_BAR_HEIGHT.toPx() } -
                    with(density) { 28.dp.toPx() } -
                    with(density) { 2.dp.toPx() }
            ).coerceAtLeast(1f)
        val paragraphGapPx = with(density) { paragraphSpacingDp.dp.toPx() }
        val headingExtraPadPx = with(density) { (paragraphSpacingDp + 18).dp.toPx() }

        val oneLineHeight =
            textMeasurer.measure(text = "测", style = baseBodyStyle, constraints = Constraints(maxWidth = measureWidth)).size.height
        val twoLineHeight =
            textMeasurer.measure(text = "测\n测", style = baseBodyStyle, constraints = Constraints(maxWidth = measureWidth)).size.height
        val lineStepPx = (twoLineHeight - oneLineHeight).coerceAtLeast(1)

        val headingOneLine =
            textMeasurer.measure(text = "测", style = headingStyle, constraints = Constraints(maxWidth = measureWidth)).size.height
        val headingTwoLine =
            textMeasurer.measure(text = "测\n测", style = headingStyle, constraints = Constraints(maxWidth = measureWidth)).size.height
        val headingLineStepPx = (headingTwoLine - headingOneLine).coerceAtLeast(1)

        val bodySizePx = with(density) { fontSize.sp.toPx() }
        val headingSizePx = with(density) { (fontSize + 4f).sp.toPx() }
        val firstLineIndentPx = if (indentEm > 0) with(density) { (indentEm * fontSize).sp.toPx().toInt() } else 0
        val measureCacheKey = "f${fontFamily.name}_s${bodySizePx.toInt()}_w${measureWidth}_i$indentEm"

        val cacheFile =
            readerCacheFile(
                context,
                readerCacheKey(
                    file = file,
                    fontSize = fontSize,
                    lineSpacing = lineSpacing,
                    marginDp = marginDp,
                    widthDp = viewportWidthPx,
                    heightDp = viewportHeightPx - with(density) { topInsetDp.toPx() }.toInt(),
                    indentEm = indentEm,
                    paragraphSpacingDp = paragraphSpacingDp,
                    fontName = fontFamily.name,
                ),
            )

        // 仅在首次打开大书时先查磁盘页边界缓存
        if (layout == null && paragraphs.size > 800) {
            val cached = withContext(Dispatchers.IO) { readPageCache(cacheFile, paragraphs.size) }
            if (cached != null) {
                val restoredDisplay =
                    cached.sourceOfDisplay.indices.map { i ->
                        val src = cached.sourceOfDisplay[i]
                        val (start, end) = cached.displayRanges[i]
                        paragraphs.getOrNull(src)?.substring(start.coerceIn(0, end), end) ?: ""
                    }
                val restoredHeadings =
                    BooleanArray(cached.sourceOfDisplay.size) { i ->
                        cached.sourceOfDisplay[i] in headingIndices && cached.displayRanges[i].first == 0
                    }
                val cachedLayout =
                    PaginatedLayout(
                        starts = cached.starts,
                        sourceOfDisplay = cached.sourceOfDisplay,
                        displayParagraphs = restoredDisplay,
                        displayIsHeading = restoredHeadings,
                        displayRanges = cached.displayRanges,
                        isFullBook = true,
                    )
                layout = cachedLayout
                anchorRequest = null
                withFrameNanos { }
                pagerState.scrollToPage(paragraphToPage(cachedLayout.starts, displayIndexOfIn(cachedLayout, anchor)))
                return@LaunchedEffect
            }
        }

        val cachedLines = lineCache.lines(measureCacheKey, paragraphs.size)
        val winRange =
            if (cachedLines != null || paragraphs.size <= 800) {
                0 until paragraphs.size
            } else {
                localWindowRange(paragraphs.size, anchor, document.chapters)
            }
        val phase1IsFull = (winRange.first == 0 && winRange.last == paragraphs.lastIndex)

        // 阶段 1：瞬时排当前章/窗口（或已有行数缓存时直接排全书），无需转圈等待
        val phase1Layout =
            withContext(Dispatchers.Default) {
                paginateRange(
                    paragraphs = paragraphs,
                    range = winRange,
                    headingIndices = headingIndices,
                    measureWidth = measureWidth,
                    pageHeight = pageHeight,
                    bodyTypeface = fontFamily.androidTypeface(),
                    bodySizePx = bodySizePx,
                    firstLineIndentPx = firstLineIndentPx,
                    oneLineHeight = oneLineHeight,
                    lineStepPx = lineStepPx,
                    paragraphGapPx = paragraphGapPx,
                    headingSizePx = headingSizePx,
                    headingOneLineHeight = headingOneLine,
                    headingLineStepPx = headingLineStepPx,
                    headingExtraPadPx = headingExtraPadPx,
                    lineCache = lineCache,
                    measureCacheKey = measureCacheKey,
                    cachedBodyLines = cachedLines,
                    isFullBook = phase1IsFull,
                )
            }
        layout = phase1Layout
        anchorRequest = null
        withFrameNanos { }
        pagerState.scrollToPage(paragraphToPage(phase1Layout.starts, displayIndexOfIn(phase1Layout, anchor)))
        if (phase1IsFull) {
            if (paragraphs.size > 800) {
                withContext(Dispatchers.IO) {
                    writePageCache(
                        cacheFile,
                        paragraphs.size,
                        phase1Layout.starts,
                        phase1Layout.sourceOfDisplay,
                        phase1Layout.displayRanges,
                    )
                }
            }
            return@LaunchedEffect
        }

        // 阶段 2：防抖后后台多核并行测量全书并无缝升级为全局页码
        delay(LAYOUT_DEBOUNCE_MS)
        val allLines =
            withContext(Dispatchers.Default) {
                val lines = IntArray(paragraphs.size)
                val sliceCount = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
                val step = ((paragraphs.size) + sliceCount - 1) / sliceCount
                coroutineScope {
                    (0 until sliceCount)
                        .mapNotNull { k ->
                            val from = k * step
                            if (from >= paragraphs.size) {
                                null
                            } else {
                                val to = minOf(from + step, paragraphs.size)
                                async {
                                    val paint =
                                        android.text.TextPaint().apply {
                                            typeface = fontFamily.androidTypeface()
                                            textSize = bodySizePx
                                            isAntiAlias = true
                                        }
                                    val estimator =
                                        ReaderLineEstimator(paint, measureWidth, lineCache, measureCacheKey, firstLineIndentPx)
                                    for (i in from until to) {
                                        lines[i] = estimator.measure(paragraphs[i])
                                    }
                                }
                            }
                        }.awaitAll()
                }
                lineCache.store(measureCacheKey, lines)
                lines
            }

        val fullLayout =
            withContext(Dispatchers.Default) {
                paginateRange(
                    paragraphs = paragraphs,
                    range = 0 until paragraphs.size,
                    headingIndices = headingIndices,
                    measureWidth = measureWidth,
                    pageHeight = pageHeight,
                    bodyTypeface = fontFamily.androidTypeface(),
                    bodySizePx = bodySizePx,
                    firstLineIndentPx = firstLineIndentPx,
                    oneLineHeight = oneLineHeight,
                    lineStepPx = lineStepPx,
                    paragraphGapPx = paragraphGapPx,
                    headingSizePx = headingSizePx,
                    headingOneLineHeight = headingOneLine,
                    headingLineStepPx = headingLineStepPx,
                    headingExtraPadPx = headingExtraPadPx,
                    lineCache = lineCache,
                    measureCacheKey = measureCacheKey,
                    cachedBodyLines = allLines,
                    isFullBook = true,
                )
            }

        val liveAnchor = (anchorRequest ?: currentParagraph).coerceIn(0, paragraphs.lastIndex.coerceAtLeast(0))
        layout = fullLayout
        anchorRequest = null
        withFrameNanos { }
        pagerState.scrollToPage(paragraphToPage(fullLayout.starts, displayIndexOfIn(fullLayout, liveAnchor)))
        withContext(Dispatchers.IO) {
            writePageCache(
                cacheFile,
                paragraphs.size,
                fullLayout.starts,
                fullLayout.sourceOfDisplay,
                fullLayout.displayRanges,
            )
        }
        PjmLogger.i(TAG_READER, "全书排版完成: ${file.name} 段落 ${paragraphs.size} 页 ${fullLayout.pageCount}")
    }

    // 3) 阅读位置落盘：始终记录精确的「源段落下标」，保证切字号/方向不丢失进度
    fun saveSourcePosition(paragraph: Int) {
        val doc = currentBook ?: return
        val total = doc.paragraphs.size.coerceAtLeast(1)
        val clamped = paragraph.coerceIn(0, total - 1)
        val ratio = (clamped.toFloat() / (total - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        prefs.edit {
            putInt(paraKey, clamped)
            putFloat(positionKey + "_ratio", ratio)
        }
    }

    LaunchedEffect(layout, currentBook) {
        if (layout == null || currentBook == null) return@LaunchedEffect
        snapshotFlow { currentParagraph }.collectLatest { para ->
            if (anchorRequest == null) {
                delay(POSITION_SAVE_DEBOUNCE_MS)
                saveSourcePosition(para)
            }
        }
    }
    DisposableEffect(file.absolutePath) {
        onDispose {
            if (layout != null && anchorRequest == null) {
                saveSourcePosition(currentParagraph)
            }
        }
    }

    // 仅在首次打开自动收起工具条；用户手动打开后除非点击关闭或翻页，不再突然消失
    LaunchedEffect(autoHidePending, showChrome, userInteractingChrome, showToc, showSearch, showSettings) {
        if (autoHidePending && showChrome && !userInteractingChrome && !showToc && !showSearch && !showSettings) {
            delay(INITIAL_CHROME_HIDE_DELAY_MS)
            showChrome = false
            autoHidePending = false
        }
    }

    // 开始滑动/滚动翻页时自动收起工具栏
    LaunchedEffect(pagerState.isScrollInProgress, lazyListState.isScrollInProgress) {
        if ((pagerState.isScrollInProgress || lazyListState.isScrollInProgress) && showChrome && !userInteractingChrome) {
            showChrome = false
            autoHidePending = false
        }
    }

    // 音量键翻页焦点同步
    LaunchedEffect(currentBook, layout, showToc, showSearch, showSettings, pageTurnMode) {
        if (currentBook == null || layout == null || showToc || showSearch || showSettings) return@LaunchedEffect
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color(theme.background))
                .onSizeChanged {
                    viewportHeightPx = it.height
                    viewportWidthPx = it.width
                },
    ) {
        when {
            loadFailure != null ->
                ReaderMessage(
                    text = stringResource(readerFailureMessageRes(loadFailure!!)),
                    color = Color(theme.foreground),
                    actionText = stringResource(R.string.reader_open_with_other_app),
                    onAction = { FileUtils.openFileWithSystemApp(context, file) },
                )
            currentBook == null || layout == null ->
                ReaderLoading(
                    text =
                        if (currentBook == null) {
                            stringResource(R.string.reader_loading)
                        } else {
                            stringResource(R.string.viewer_text_paginating)
                        },
                    color = Color(theme.foreground),
                )
            else -> {
                val activeLayout = layout!!
                val totalPages = activeLayout.pageCount
                val chapterIndex by remember(currentBook, currentParagraph) {
                    derivedStateOf { currentBook.chapterIndexAt(currentParagraph) }
                }
                val turnTo: (Int) -> Unit =
                    remember(pagerState) {
                        { target ->
                            val clamped = target.coerceIn(0, (pagerState.pageCount - 1).coerceAtLeast(0))
                            if (clamped != pagerState.currentPage) {
                                scope.launch { pagerState.animateScrollToPage(clamped) }
                            }
                        }
                    }

                fun toggleChrome() {
                    autoHidePending = false
                    showChrome = !showChrome
                }

                if (pageTurnMode == PageTurnMode.Vertical) {
                    SelectionContainer {
                        LazyColumn(
                            state = lazyListState,
                            contentPadding =
                                PaddingValues(
                                    top = topInsetDp + READER_TOP_BAR_HEIGHT + 10.dp,
                                    bottom = 52.dp,
                                ),
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = marginDp.dp)
                                    .focusRequester(focusRequester)
                                    .focusable()
                                    .onPreviewKeyEvent { event ->
                                        if (!volumeKeyPaging || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        val stepPx = (viewportHeightPx * 0.78f).coerceAtLeast(200f)
                                        when (event.key) {
                                            Key.VolumeDown -> {
                                                scope.launch { lazyListState.animateScrollBy(-stepPx) }
                                                true
                                            }
                                            Key.VolumeUp -> {
                                                scope.launch { lazyListState.animateScrollBy(stepPx) }
                                                true
                                            }
                                            else -> false
                                        }
                                    }.pointerInput(tapTurnMode) {
                                        detectTapGestures(
                                            onLongPress = { selectionActive.value = true },
                                        ) { offset ->
                                            if (selectionActive.value || textToolbar.status == TextToolbarStatus.Shown) {
                                                selectionActive.value = false
                                                return@detectTapGestures
                                            }
                                            if (tapTurnMode == TapTurnMode.SwipeOnly) {
                                                toggleChrome()
                                                return@detectTapGestures
                                            }
                                            val stepPx = (viewportHeightPx * 0.78f).coerceAtLeast(200f)
                                            when {
                                                offset.y < size.height * 0.25f ->
                                                    scope.launch {
                                                        val delta = if (tapTurnMode == TapTurnMode.OneHandNext) stepPx else -stepPx
                                                        lazyListState.animateScrollBy(delta)
                                                    }
                                                offset.y > size.height * 0.75f ->
                                                    scope.launch { lazyListState.animateScrollBy(stepPx) }
                                                else -> toggleChrome()
                                            }
                                        }
                                    },
                        ) {
                            itemsIndexed(activeLayout.displayParagraphs) { index, paragraph ->
                                val isHeading = activeLayout.displayIsHeading.getOrNull(index) == true
                                val isSpoken = ttsController.active && activeLayout.sourceOfDisplay.getOrNull(index) == ttsController.currentParagraph
                                Text(
                                    text = paragraph,
                                    style = if (isHeading) headingStyle else bodyStyle,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .then(
                                                if (isSpoken) {
                                                    Modifier.background(Color(theme.foreground).copy(alpha = 0.09f), RoundedCornerShape(6.dp))
                                                } else {
                                                    Modifier
                                                },
                                            ).padding(
                                                top = if (isHeading) 12.dp else 0.dp,
                                                bottom = (if (isHeading) paragraphSpacingDp + 6 else paragraphSpacingDp).dp,
                                            ),
                                )
                            }
                        }
                    }
                } else {
                    HorizontalPager(
                        state = pagerState,
                        userScrollEnabled = true,
                        flingBehavior =
                            PagerDefaults.flingBehavior(
                                state = pagerState,
                                pagerSnapDistance = PagerSnapDistance.atMost(1),
                                decayAnimationSpec = exponentialDecay(frictionMultiplier = 0.6f),
                                snapAnimationSpec = tween(durationMillis = 260),
                                snapPositionalThreshold = 0.18f,
                            ),
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .focusRequester(focusRequester)
                                .focusable()
                                .onPreviewKeyEvent { event ->
                                    if (!volumeKeyPaging) return@onPreviewKeyEvent false
                                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (event.key) {
                                        Key.VolumeDown -> {
                                            turnTo(pagerState.currentPage - 1)
                                            true
                                        }
                                        Key.VolumeUp -> {
                                            turnTo(pagerState.currentPage + 1)
                                            true
                                        }
                                        else -> false
                                    }
                                }.pointerInput(tapTurnMode) {
                                    detectTapGestures(
                                        onLongPress = { selectionActive.value = true },
                                    ) { offset ->
                                        if (selectionActive.value || textToolbar.status == TextToolbarStatus.Shown) {
                                            selectionActive.value = false
                                            return@detectTapGestures
                                        }
                                        when (tapTurnMode) {
                                            TapTurnMode.SwipeOnly -> toggleChrome()
                                            TapTurnMode.OneHandNext ->
                                                when {
                                                    offset.x < size.width * 0.28f || offset.x > size.width * 0.72f ->
                                                        turnTo(pagerState.currentPage + 1)
                                                    else -> toggleChrome()
                                                }
                                            TapTurnMode.Sides ->
                                                when {
                                                    offset.x < size.width * 0.3f -> turnTo(pagerState.currentPage - 1)
                                                    offset.x > size.width * 0.7f -> turnTo(pagerState.currentPage + 1)
                                                    else -> toggleChrome()
                                                }
                                        }
                                    }
                                },
                    ) { index ->
                        val bounds = pageBounds(activeLayout.displayParagraphs.size, activeLayout.starts, index)
                        SelectionContainer {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .statusBarsPadding()
                                        .padding(
                                            start = marginDp.dp,
                                            end = marginDp.dp,
                                            top = READER_TOP_BAR_HEIGHT,
                                            bottom = 28.dp,
                                        ),
                            ) {
                                for (dIdx in bounds) {
                                    val paragraph = activeLayout.displayParagraphs[dIdx]
                                    val isHeading = activeLayout.displayIsHeading.getOrNull(dIdx) == true
                                    val isSpoken =
                                        ttsController.active &&
                                            activeLayout.sourceOfDisplay.getOrNull(dIdx) == ttsController.currentParagraph
                                    Text(
                                        text = paragraph,
                                        style = if (isHeading) headingStyle else bodyStyle,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .then(
                                                    if (isSpoken) {
                                                        Modifier.background(Color(theme.foreground).copy(alpha = 0.09f), RoundedCornerShape(6.dp))
                                                    } else {
                                                        Modifier
                                                    },
                                                ).padding(
                                                    top = if (isHeading) 12.dp else 0.dp,
                                                    bottom = (if (isHeading) paragraphSpacingDp + 6 else paragraphSpacingDp).dp,
                                                ),
                                    )
                                }
                            }
                        }
                    }
                }

                // 顶部 + 底部常驻阅读进度微标（工具栏收起时显示）
                val totalBookPara = currentBook.paragraphs.size.coerceAtLeast(1)
                val currentChapterTitle = currentBook.chapters.getOrNull(chapterIndex)?.title
                val footerText =
                    when {
                        pageTurnMode == PageTurnMode.Vertical || !activeLayout.isFullBook ->
                            percentOf(currentParagraph, totalBookPara).toString() + "%"
                        else ->
                            (pagerState.currentPage + 1).toString() + " / " + totalPages +
                                "  ·  " + percentOf(pagerState.currentPage, totalPages) + "%"
                    }
                if (!currentChapterTitle.isNullOrBlank()) {
                    Text(
                        text = currentChapterTitle,
                        color = Color(theme.foreground).copy(alpha = 0.42f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        modifier =
                            Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = marginDp.dp, end = 120.dp, bottom = 10.dp),
                    )
                }
                Text(
                    text = footerText + if (currentBook.truncated) "  ·  " + stringResource(R.string.reader_truncated) else "",
                    color = Color(theme.foreground).copy(alpha = 0.45f),
                    fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = marginDp.dp, bottom = 10.dp),
                )

                // TTS 听书悬浮条
                if (ttsController.active) {
                    ReaderTtsBar(
                        playing = ttsController.playing,
                        snippet = currentBook.paragraphs.getOrNull(ttsController.currentParagraph).orEmpty(),
                        speechRate = ttsController.speechRate,
                        sleepMinutes = ttsController.sleepMinutes,
                        errorMessage = ttsController.errorMessage,
                        onPrev = { ttsController.previousParagraph() },
                        onTogglePlay = { ttsController.startOrToggle(currentParagraph) },
                        onNext = { ttsController.nextParagraph() },
                        onCycleSpeed = { ttsController.cycleSpeed() },
                        onCycleSleep = { ttsController.cycleSleepTimer() },
                        onClose = { ttsController.stopAndClose() },
                        modifier =
                            Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = if (showChrome) 136.dp else 32.dp),
                    )
                }

                // 顶栏与底栏浮层
                AnimatedVisibility(
                    visible = showChrome,
                    enter = fadeIn() + slideInVertically { -it },
                    exit = fadeOut() + slideOutVertically { -it },
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    ReaderTopBar(
                        title = currentBook.title?.takeIf { it.isNotBlank() } ?: title,
                        subtitle = currentChapterTitle ?: currentBook.author,
                        bookmarked = currentParagraph in bookmarks,
                        onBack = onBack,
                        onOpenSearch = { showSearch = true },
                        onToggleBookmark = { toggleBookmark(currentParagraph) },
                    )
                }

                val currentSeekFraction =
                    if (pageTurnMode == PageTurnMode.Horizontal && activeLayout.isFullBook) {
                        pagerState.currentPage.toFloat() / (totalPages - 1).coerceAtLeast(1)
                    } else {
                        currentParagraph.toFloat() / (totalBookPara - 1).coerceAtLeast(1)
                    }

                AnimatedVisibility(
                    visible = showChrome,
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    ReaderBottomBar(
                        progress = currentSeekFraction,
                        progressDetail =
                            if (pageTurnMode == PageTurnMode.Horizontal && activeLayout.isFullBook) {
                                "${pagerState.currentPage + 1} / $totalPages  ·  ${percentOf(pagerState.currentPage, totalPages)}%"
                            } else {
                                "${percentOf(currentParagraph, totalBookPara)}%"
                            },
                        seekPreviewLabel = { f ->
                            val pct = (f * 100f).roundToInt().coerceIn(0, 100)
                            if (pageTurnMode == PageTurnMode.Horizontal && activeLayout.isFullBook) {
                                val tp = (f * (totalPages - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, totalPages - 1)
                                val disp = activeLayout.starts.getOrNull(tp) ?: 0
                                val src = activeLayout.sourceOfDisplay.getOrNull(disp) ?: 0
                                val ch = currentBook.chapters.getOrNull(currentBook.chapterIndexAt(src))?.title
                                if (ch != null) "$ch\n$pct%  ·  ${tp + 1} / $totalPages" else "$pct%  ·  ${tp + 1} / $totalPages"
                            } else {
                                val src = (f * (totalBookPara - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, totalBookPara - 1)
                                val ch = currentBook.chapters.getOrNull(currentBook.chapterIndexAt(src))?.title
                                if (ch != null) "$ch\n$pct%" else "$pct%"
                            }
                        },
                        hasChapters = currentBook.chapters.isNotEmpty(),
                        canPrevChapter = chapterIndex > 0,
                        canNextChapter = chapterIndex < currentBook.chapters.lastIndex,
                        isDarkTheme = theme.isDark,
                        ttsActive = ttsController.active,
                        onPrevChapter = {
                            val prev = currentBook.chapters.getOrNull(chapterIndex - 1) ?: return@ReaderBottomBar
                            jumpToSourceParagraph(prev.startParagraph)
                        },
                        onNextChapter = {
                            val next = currentBook.chapters.getOrNull(chapterIndex + 1) ?: return@ReaderBottomBar
                            jumpToSourceParagraph(next.startParagraph)
                        },
                        onSeekCommit = { f ->
                            if (pageTurnMode == PageTurnMode.Horizontal && activeLayout.isFullBook) {
                                val tp = (f * (totalPages - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, totalPages - 1)
                                scope.launch { pagerState.scrollToPage(tp) }
                            } else {
                                val src = (f * (totalBookPara - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, totalBookPara - 1)
                                jumpToSourceParagraph(src)
                            }
                        },
                        onOpenToc = { showToc = true },
                        onToggleTts = { ttsController.startOrToggle(currentParagraph) },
                        onToggleDayNight = {
                            val nextTheme =
                                if (theme.isDark) {
                                    prefs.getInt(PREF_LAST_LIGHT_THEME, 1).coerceIn(0, READER_THEMES.lastIndex)
                                } else {
                                    prefs.getInt(PREF_LAST_DARK_THEME, 0).coerceIn(0, READER_THEMES.lastIndex)
                                }
                            themeIndex = nextTheme
                            prefs.edit { putInt(PREF_THEME_INDEX, nextTheme) }
                        },
                        onOpenSettings = { showSettings = true },
                        onInteracting = { userInteractingChrome = it },
                    )
                }
            }
        }
    }

    if (showSettings) {
        ReaderSettingsSheet(
            fontSize = fontSize,
            lineSpacing = lineSpacing,
            paragraphSpacingDp = paragraphSpacingDp,
            marginDp = marginDp,
            themeIndex = themeIndex,
            fontFamily = fontFamily,
            volumeKeyPaging = volumeKeyPaging,
            keepScreenOn = keepScreenOn,
            brightness = brightness,
            indentEm = indentEm,
            pageTurnMode = pageTurnMode,
            tapTurnMode = tapTurnMode,
            onFontSize = {
                fontSize = it
                prefs.edit { putFloat(PREF_FONT_SIZE, it) }
            },
            onLineSpacing = {
                lineSpacing = it
                prefs.edit { putFloat(PREF_LINE_SPACING, it) }
            },
            onParagraphSpacing = {
                paragraphSpacingDp = it
                prefs.edit { putInt(PREF_PARAGRAPH_SPACING, it) }
            },
            onMargin = {
                marginDp = it
                prefs.edit { putInt(PREF_MARGIN_DP, it) }
            },
            onTheme = {
                themeIndex = it
                prefs.edit {
                    putInt(PREF_THEME_INDEX, it)
                    if (READER_THEMES[it].isDark) {
                        putInt(PREF_LAST_DARK_THEME, it)
                    } else {
                        putInt(PREF_LAST_LIGHT_THEME, it)
                    }
                }
            },
            onFontFamily = {
                fontFamily = it
                prefs.edit { putString(PREF_FONT_FAMILY, it.name) }
            },
            onVolumeKeyPaging = {
                volumeKeyPaging = it
                prefs.edit { putBoolean(PREF_VOLUME_KEY_PAGING, it) }
            },
            onKeepScreenOn = {
                keepScreenOn = it
                prefs.edit { putBoolean(PREF_KEEP_SCREEN_ON, it) }
            },
            onBrightness = {
                brightness = it
                prefs.edit { putFloat(PREF_BRIGHTNESS, it) }
            },
            onIndent = {
                indentEm = it
                prefs.edit { putInt(PREF_INDENT, it) }
            },
            onPageTurnMode = {
                pageTurnMode = it
                prefs.edit { putString(PREF_PAGE_TURN, it.name) }
            },
            onTapTurnMode = {
                tapTurnMode = it
                prefs.edit { putString(PREF_TAP_TURN, it.name) }
            },
            onReset = {
                fontSize = 18f
                lineSpacing = 1.8f
                paragraphSpacingDp = 8
                marginDp = 18
                themeIndex = 0
                fontFamily = ReaderFontFamily.Serif
                indentEm = 2
                pageTurnMode = PageTurnMode.Horizontal
                tapTurnMode = TapTurnMode.Sides
                keepScreenOn = false
                brightness = -1f
                prefs.edit {
                    putFloat(PREF_FONT_SIZE, 18f)
                    putFloat(PREF_LINE_SPACING, 1.8f)
                    putInt(PREF_PARAGRAPH_SPACING, 8)
                    putInt(PREF_MARGIN_DP, 18)
                    putInt(PREF_THEME_INDEX, 0)
                    putString(PREF_FONT_FAMILY, ReaderFontFamily.Serif.name)
                    putInt(PREF_INDENT, 2)
                    putString(PREF_PAGE_TURN, PageTurnMode.Horizontal.name)
                    putString(PREF_TAP_TURN, TapTurnMode.Sides.name)
                    putBoolean(PREF_KEEP_SCREEN_ON, false)
                    putFloat(PREF_BRIGHTNESS, -1f)
                }
            },
            onDismiss = { showSettings = false },
        )
    }

    if (showToc && currentBook != null) {
        val active = layout
        ReaderTocSheet(
            chapters = currentBook.chapters,
            paragraphs = currentBook.paragraphs,
            bookmarks = bookmarks.sorted(),
            currentParagraph = currentParagraph,
            pageStarts = active?.starts.orEmpty(),
            pageCount = (active?.pageCount ?: 1).coerceAtLeast(1),
            isVerticalMode = pageTurnMode == PageTurnMode.Vertical || active?.isFullBook != true,
            displayIndexOf = { src -> active?.let { displayIndexOfIn(it, src) } ?: src },
            onJumpToParagraph = { paragraph ->
                showToc = false
                jumpToSourceParagraph(paragraph)
            },
            onToggleBookmark = { toggleBookmark(it) },
            onDismiss = { showToc = false },
        )
    }

    if (showSearch && currentBook != null) {
        ReaderSearchSheet(
            book = currentBook,
            onJumpToParagraph = { paragraph -> jumpToSourceParagraph(paragraph) },
            onDismiss = { showSearch = false },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

private fun readerFailureMessageRes(reason: BookLoadFailure): Int =
    when (reason) {
        BookLoadFailure.UNSUPPORTED_FORMAT -> R.string.reader_fail_unsupported_format
        BookLoadFailure.FILE_UNREADABLE -> R.string.reader_fail_unreadable
        BookLoadFailure.CORRUPTED -> R.string.reader_fail_corrupted
        BookLoadFailure.DRM_PROTECTED -> R.string.reader_fail_drm
        BookLoadFailure.FIXED_LAYOUT -> R.string.reader_fail_fixed_layout
        BookLoadFailure.DECODE_FAILED -> R.string.reader_fail_decode
    }
