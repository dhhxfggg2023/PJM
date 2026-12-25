package com.dhhxfggg.pjm.ui.screen

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.reader.BookDocument
import com.dhhxfggg.pjm.domain.reader.BookLoadFailure
import com.dhhxfggg.pjm.domain.reader.BookLoadResult
import com.dhhxfggg.pjm.domain.reader.BookLoader
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.theme.LocalAppDarkTheme
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private const val POSITION_SAVE_DEBOUNCE_MS = 400L
internal const val LAYOUT_DEBOUNCE_MS = 150L
private const val INITIAL_CHROME_HIDE_DELAY_MS = 2200L
internal val READER_TOP_BAR_HEIGHT = 52.dp

/** 页脚（章节名 + 页码）占用的底部留白；真正的底部还要叠加系统导航条高度 */
internal val READER_FOOTER_BAND = 28.dp

/**
 *
 * 一次翻页会冲过头再弹回来 —— 阅读时这会让人以为「翻多了」。
 * 220ms 的线性收尾与其它页面的位移节奏一致，也足够快。
 */
private const val PAGE_TURN_MS = 220

/** 翻一屏用的动画：同样不用弹簧，避免手指停下后还在弹 */
private val SCROLL_STEP_SPEC: androidx.compose.animation.core.AnimationSpec<Float> =
    tween(PAGE_TURN_MS, easing = FastOutSlowInEasing)

internal const val PREF_FONT_SIZE = "font_size"
internal const val PREF_LINE_SPACING = "line_spacing"
internal const val PREF_PARAGRAPH_SPACING = "paragraph_spacing_dp"
internal const val PREF_MARGIN_DP = "margin_dp"
internal const val PREF_THEME_INDEX = "theme_index"
internal const val PREF_LAST_LIGHT_THEME = "last_light_theme"
internal const val PREF_LAST_DARK_THEME = "last_dark_theme"
internal const val PREF_FONT_FAMILY = "font_family"
internal const val PREF_VOLUME_KEY_PAGING = "volume_key_paging"
internal const val PREF_PAGE_TURN = "page_turn_mode"
internal const val PREF_TAP_TURN = "tap_turn_mode"
internal const val PREF_INDENT = "paragraph_indent_em"
internal const val PREF_KEEP_SCREEN_ON = "keep_screen_on"
internal const val PREF_BRIGHTNESS = "reader_brightness"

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
    val layoutState = remember(file.absolutePath) { mutableStateOf<PaginatedLayout?>(null) }
    var layout by layoutState
    val anchorRequestState = remember(file.absolutePath) { mutableStateOf<Int?>(null) }
    var anchorRequest by anchorRequestState
    var anchorGeneration by remember(file.absolutePath) { mutableIntStateOf(0) }

    val lineCache = remember { ReaderLineCache() }
    val textMeasurer = rememberTextMeasurer()
    var fontSize by remember { mutableFloatStateOf(prefs.getFloat(PREF_FONT_SIZE, 18f)) }
    var lineSpacing by remember { mutableFloatStateOf(prefs.getFloat(PREF_LINE_SPACING, 1.8f)) }
    var paragraphSpacingDp by remember { mutableIntStateOf(prefs.getInt(PREF_PARAGRAPH_SPACING, 8)) }
    var marginDp by remember { mutableIntStateOf(prefs.getInt(PREF_MARGIN_DP, 18)) }
    var savedThemeIndex by remember { mutableIntStateOf(prefs.getInt(PREF_THEME_INDEX, -1)) }
    val appIsDark = LocalAppDarkTheme.current
    val themeIndex = resolveReaderThemeIndex(savedThemeIndex.takeIf { it >= 0 }, appIsDark)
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
    val theme = READER_THEMES[themeIndex]
    // 顶栏固定深色底，进入时状态栏图标切浅色；退出时恢复应用主题明暗
    DisposableEffect(theme.isDark, appIsDark) {
        syncReaderSystemBars(context, inReader = true, appIsDark = appIsDark)
        onDispose { syncReaderSystemBars(context, inReader = false, appIsDark = appIsDark) }
    }
    val topInsetDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // 底部系统导航条（手势条/三键栏）的高度。
    //
    // 应用是 edge-to-edge 的：正文如果只按固定的 28dp 留白，在导航条更高的机型上
    // 就会画进系统区域 —— 表现是页底最后一行被导航条遮掉半行。
    // 这个高度因机型/导航方式而异（24~48dp），不能写死。
    val bottomInsetDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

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

    val currentParagraphState =
        remember(layout, pagerState, pageTurnMode, lazyListState) {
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
    val currentParagraph by currentParagraphState

    val displayIndexOfIn: (PaginatedLayout, Int) -> Int = { active, source ->
        val idx = firstSourceAtLeast(active.sourceOfDisplay, source)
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

    // 1) 加载书籍并解析章节
    LaunchedEffect(file.absolutePath) {
        val loaded =
            withContext(Dispatchers.IO) {
                cleanStalePageCaches(context)
                BookLoader.loadWithReason(file)
            }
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
            }
            is BookLoadResult.Failure -> {
                book = null
                loadFailure = loaded.reason
            }
        }
    }

    val currentBook = book
    // 阅读器面板是层内页面栈：系统返回必须先关最上层的一个面板，
    // 而不是直接 pop 整个阅读器路由（从聊天附件打开时会直接关闭全屏窗口）。
    // 优先级与视觉叠放一致：搜索/目录最上，设置次之。
    BackHandler(
        enabled = (showSearch && currentBook != null) || (showToc && currentBook != null) || showSettings,
    ) {
        when {
            showSearch && currentBook != null -> showSearch = false
            showToc && currentBook != null -> showToc = false
            showSettings -> showSettings = false
        }
    }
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

    ReaderPaginationEffect(
        file = file,
        context = context,
        density = density,
        currentBook = currentBook,
        fontSize = fontSize,
        lineSpacing = lineSpacing,
        paragraphSpacingDp = paragraphSpacingDp,
        marginDp = marginDp,
        viewportWidthPx = viewportWidthPx,
        viewportHeightPx = viewportHeightPx,
        topInsetDp = topInsetDp,
        bottomInsetDp = bottomInsetDp,
        indentEm = indentEm,
        fontFamily = fontFamily,
        pageTurnMode = pageTurnMode,
        anchorGeneration = anchorGeneration,
        headingIndices = headingIndices,
        baseBodyStyle = baseBodyStyle,
        headingStyle = headingStyle,
        lineCache = lineCache,
        textMeasurer = textMeasurer,
        pagerState = pagerState,
        lazyListState = lazyListState,
        layoutState = layoutState,
        anchorRequestState = anchorRequestState,
        currentParagraphState = currentParagraphState,
    )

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
                                // 显式给 tween 而不是用默认的弹簧：
                                // `animateScrollToPage` 默认是带弹性的 spring，翻一页会**冲过头再弹回来**，
                                // 手指一快就翻两页；用户的原话是「弹性过大，翻页不方便」。
                                // 阅读时翻页应当是确定的位移，不是带惯性的甩动。
                                scope.launch {
                                    pagerState.animateScrollToPage(
                                        clamped,
                                        animationSpec = tween(PAGE_TURN_MS, easing = FastOutSlowInEasing),
                                    )
                                }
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
                                    // 底部留白也要让出系统导航条：否则滚到底时最后几行
                                    // 停在导航条后面，同样是「文字被遮挡」
                                    bottom = 52.dp + bottomInsetDp,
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
                                                scope.launch { lazyListState.animateScrollBy(-stepPx, SCROLL_STEP_SPEC) }
                                                true
                                            }
                                            Key.VolumeUp -> {
                                                scope.launch { lazyListState.animateScrollBy(stepPx, SCROLL_STEP_SPEC) }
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
                                                        lazyListState.animateScrollBy(delta, SCROLL_STEP_SPEC)
                                                    }
                                                offset.y > size.height * 0.75f ->
                                                    scope.launch { lazyListState.animateScrollBy(stepPx, SCROLL_STEP_SPEC) }
                                                else -> toggleChrome()
                                            }
                                        }
                                    },
                        ) {
                            itemsIndexed(activeLayout.displayParagraphs) { index, paragraph ->
                                val isHeading = activeLayout.displayIsHeading.getOrNull(index) == true
                                Text(
                                    text = paragraph,
                                    style = if (isHeading) headingStyle else bodyStyle,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(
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
                                            // 与 pageHeight 的减项**同源**：页脚带 + 导航条。
                                            // 渲染区的底边和排版算出来的底边必须是同一个数，
                                            // 差多少，页底就会多塞多少内容。
                                            bottom = READER_FOOTER_BAND + bottomInsetDp,
                                        ),
                            ) {
                                for (dIdx in bounds) {
                                    val paragraph = activeLayout.displayParagraphs[dIdx]
                                    val isHeading = activeLayout.displayIsHeading.getOrNull(dIdx) == true
                                    // 续排段不缩进：
                                    // 1) 它是一句话的后半截，首行缩进只属于段落的第一行；
                                    // 2) 它的高度是按「不缩进」排出来的行数算的，缩进会让它多折一行，
                                    //    这一页就装不下 —— 表现是页底最后一行被切掉一半。
                                    val isContinuation = isContinuationChunk(activeLayout.displayRanges.getOrNull(dIdx))
                                    Text(
                                        text = paragraph,
                                        style =
                                            when {
                                                isHeading -> headingStyle
                                                isContinuation -> baseBodyStyle
                                                else -> bodyStyle
                                            },
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(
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
                                // 页脚文字抬到导航条之上：它和正文一样是应用内容，
                                // 压在系统手势条上既看不清、也点不到
                                .padding(start = marginDp.dp, end = 120.dp, bottom = PjmSpacing.Compact + bottomInsetDp),
                    )
                }
                Text(
                    text = footerText + if (currentBook.truncated) "  ·  " + stringResource(R.string.reader_truncated) else "",
                    color = Color(theme.foreground).copy(alpha = 0.45f),
                    fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = marginDp.dp, bottom = PjmSpacing.Compact + bottomInsetDp),
                )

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
                        onToggleDayNight = {
                            val nextTheme = if (theme.isDark) READER_THEME_PAPER_INDEX else READER_THEME_NIGHT_INDEX
                            savedThemeIndex = nextTheme
                            prefs.edit { putInt(PREF_THEME_INDEX, nextTheme) }
                        },
                        onOpenSettings = { showSettings = true },
                        onInteracting = { userInteractingChrome = it },
                    )
                }
            }
        }
    }

    ReaderPanels(
        prefs = prefs,
        visible = showSettings,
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
        currentBook = currentBook,
        layout = layout,
        currentParagraph = currentParagraph,
        bookmarks = bookmarks,
        showToc = showToc,
        showSearch = showSearch,
        onJumpToSource = jumpToSourceParagraph,
        onToggleBookmark = { toggleBookmark(it) },
        onCloseToc = { showToc = false },
        onCloseSearch = { showSearch = false },
        onCloseSettings = { showSettings = false },
        onFontSize = { fontSize = it },
        onLineSpacing = { lineSpacing = it },
        onParagraphSpacing = { paragraphSpacingDp = it },
        onMargin = { marginDp = it },
        onTheme = { savedThemeIndex = it },
        onFontFamily = { fontFamily = it },
        onVolumeKeyPaging = { volumeKeyPaging = it },
        onKeepScreenOn = { keepScreenOn = it },
        onBrightness = { brightness = it },
        onIndent = { indentEm = it },
        onPageTurnMode = { pageTurnMode = it },
        onTapTurnMode = { tapTurnMode = it },
        onReset = {
            fontSize = 18f
            lineSpacing = 1.8f
            paragraphSpacingDp = 8
            marginDp = 18
            savedThemeIndex = -1
            fontFamily = ReaderFontFamily.Serif
            indentEm = 2
            pageTurnMode = PageTurnMode.Horizontal
            tapTurnMode = TapTurnMode.Sides
            keepScreenOn = false
            brightness = -1f
        },
    )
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
