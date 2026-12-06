package com.dhhxfggg.pjm.ui.screen

import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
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
import com.dhhxfggg.pjm.domain.reader.BookDocument
import com.dhhxfggg.pjm.domain.reader.BookLoader
import com.dhhxfggg.pjm.domain.reader.Paginator
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

// 小说与电子书阅读器。
//
// 几个关键设计：
// 1. 格式：TXT / EPUB / FB2 / HTML / Markdown 统一走 BookLoader，
//    解析结果都是「段落 + 章节」，排版与交互只有一份实现。
// 2. 编码：BOM + UTF-16 字节规律 + 多候选编码打分，中文 GBK 书不再整本乱码。
// 3. 章节：强特征（第 X 章 / Chapter N / 序章…）+ 弱特征兜底，且排除正文长句。
// 4. 分页：分页算法抽成纯函数 Paginator（可单测），量高仍按核数并行；
//    页边界缓存按排版参数组合存，换字号再换回来不用重排。
// 5. 阅读体验：书名/作者、章节进度、上一章/下一章、目录层级缩进、页内进度。

/** 阅读器配色方案 */
internal data class ReaderTheme(
    @androidx.annotation.StringRes val nameRes: Int,
    val background: Long,
    val foreground: Long,
)

/** 常用阅读配色：夜间、纸黄、护眼、纯白、深蓝、高对比 */
internal val READER_THEMES =
    listOf(
        ReaderTheme(R.string.reader_theme_night, 0xFF0D0D0F, 0xFFE7E2D6),
        ReaderTheme(R.string.reader_theme_paper, 0xFFF6EFE3, 0xFF3B332A),
        ReaderTheme(R.string.reader_theme_eye, 0xFFCCE8CF, 0xFF20301F),
        ReaderTheme(R.string.reader_theme_white, 0xFFFFFFFF, 0xFF1D1D1F),
        ReaderTheme(R.string.reader_theme_navy, 0xFF14202E, 0xFFC9D6E3),
        ReaderTheme(R.string.reader_theme_contrast, 0xFF000000, 0xFFFFFFFF),
    )

/** 阅读位置落盘的防抖窗口：翻页很密时不必每页写一次 SharedPreferences */
private const val POSITION_SAVE_DEBOUNCE_MS = 400L

/** 字号/行距/边距连点的合并窗口：等手停下来再整本重排 */
private const val LAYOUT_DEBOUNCE_MS = 150L

/** 工具条自动隐藏延迟 */
private const val CHROME_HIDE_DELAY_MS = 2800L

private const val TAG_READER = "Reader"

/** 音量键翻页开关的存储键（全局设置，不按书区分） */
private const val PREF_VOLUME_KEY_PAGING = "volume_key_paging"

/**
 * @param file 书文件
 * @param title 库里显示的名字（解析出书名后优先显示书名）
 * @param onBack 返回
 */
@Suppress("WrongConstant")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    file: File,
    title: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val prefs = remember { context.getSharedPreferences("pjm_reader", android.content.Context.MODE_PRIVATE) }
    // 键必须用稳定摘要而不是 `String.hashCode()`：后者只有 32 位，万级文件下按生日问题
    // 已有约 2% 的碰撞概率。两本书的路径哈希相撞时会共用同一份阅读进度与同一组书签，
    // 表现为打开 A 书跳到 B 书的位置、书签互相串台。
    val fileKey = remember(file.absolutePath) { readerFileKey(file.absolutePath) }
    val positionKey = remember(fileKey) { "page_" + fileKey }
    // 书签键带版本号：「页码」与「段落下标」语义完全不同，沿用同一个键会把旧库里第 50 页的
    // 书签当成第 50 段读出来，直接跳到书开头。换键让旧书签自然失效，比跳到错位置好。
    val bookmarkKey = remember(fileKey) { "bm2_" + fileKey }

    var book by remember(file.absolutePath) { mutableStateOf<BookDocument?>(null) }
    var loadFailed by remember(file.absolutePath) { mutableStateOf(false) }
    // 可用视口尺寸：直接量根容器，而不是读 Configuration（分屏/悬浮窗下 Configuration 会偏大）
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var pages by remember(file.absolutePath) { mutableStateOf<List<List<String>>?>(null) }
    // 每页起始段落下标：章节跳转、当前章判定都要靠它把「页」映射回「段落」
    var pageStarts by remember(file.absolutePath) { mutableStateOf<List<Int>>(emptyList()) }
    var layoutDone by remember(file.absolutePath) { mutableStateOf(false) }
    // 行数缓存跨重排复用：字号/页宽不变但行距变化时，断行结果完全一样，不必从头算
    val lineCache = remember { ReaderLineCache() }
    // 与正文渲染共用同一个测量器：分页高度必须来自真实行盒，不能用「行数 × 行距」的理想公式
    val textMeasurer = rememberTextMeasurer()
    var fontSize by remember { mutableFloatStateOf(prefs.getFloat("font_size", 17f)) }
    var lineSpacing by remember { mutableFloatStateOf(prefs.getFloat("line_spacing", 1.8f)) }
    var marginDp by remember { mutableIntStateOf(prefs.getInt("margin_dp", 18)) }
    var themeIndex by remember { mutableIntStateOf(prefs.getInt("theme_index", 0)) }
    var showChrome by remember { mutableStateOf(true) }
    var showToc by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    // 音量键翻页：默认开（这是阅读器的主交互）。关闭后按键不再被消费，交回系统调音量（#206）
    var volumeKeyPaging by remember { mutableStateOf(prefs.getBoolean(PREF_VOLUME_KEY_PAGING, true)) }
    // 当前是否有选区：非空表示用户正在选字，此时点击不应触发翻页（#205）。
    //
    // Compose 1.11 的 Selection / SelectionManager 是 internal，拿不到「当前选区」对象；
    // 这里用两个公开信号判断：
    // 1. 长按开始选字（onLongPress）—— 选字手势一定从长按开始；
    // 2. 选字工具条处于显示状态（TextToolbarStatus.Shown）—— 选区还在。
    // 两者任一成立就不翻页，否则用户点一下取消选区就会连带跳页、刚选的内容全丢。
    //
    // 用 MutableState 而不是 rememberUpdatedState：手势回调里要能写回这个标记。
    // 读的是状态对象本身，pointerInput(Unit) 的 lambda 虽然不随重组重启，
    // 但每次读到的是最新值。
    val selectionActive = remember { mutableStateOf(false) }
    // 选字工具条：在组合期取一次（CompositionLocal 只能在组合期读），
    // 之后在手势回调里读它的 status 字段即可
    val textToolbar = LocalTextToolbar.current
    // 书签按「段落下标」存，不按页码：换字号/换行距后页数会变，页码书签会全部错位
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
    val focusRequester =
        remember {
            androidx.compose.ui.focus
                .FocusRequester()
        }
    val pagerState = rememberPagerState(0) { (pages?.size ?: 1).coerceAtLeast(1) }
    val theme = READER_THEMES[themeIndex.coerceIn(0, READER_THEMES.size - 1)]
    val topInsetDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // 当前页起始段落：章节判定与书签定位都以段落为准，页码会随字号变化而段落不会
    val currentParagraph by remember(pageStarts, pagerState) {
        derivedStateOf { pageStarts.getOrNull(pagerState.currentPage) ?: 0 }
    }

    // 1) 解析：格式识别 + 章节识别 + 编码判定都在 IO 线程完成
    LaunchedEffect(file.absolutePath) {
        cleanStalePageCaches(context)
        val loaded = withContext(Dispatchers.IO) { BookLoader.load(file) }
        book = loaded
        loadFailed = loaded == null
    }

    val currentBook = book

    // 正文样式：分页测量与实际渲染必须共用同一份，否则行盒高度对不上，页面底部会空出来
    val style =
        TextStyle(
            fontSize = fontSize.sp,
            lineHeight = (fontSize * lineSpacing).sp,
            fontFamily = FontFamily.Serif,
            color = Color(theme.foreground),
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )

    // 2) 分页：字号/行距/边距/屏幕尺寸/可用高度任一变化都重排（带防抖）
    LaunchedEffect(
        currentBook,
        fontSize,
        lineSpacing,
        marginDp,
        viewportWidthPx,
        viewportHeightPx,
        topInsetDp,
    ) {
        val document = currentBook ?: return@LaunchedEffect
        if (viewportHeightPx <= 0 || viewportWidthPx <= 0) return@LaunchedEffect
        delay(LAYOUT_DEBOUNCE_MS)
        pages = null
        layoutDone = false

        val paragraphs = document.paragraphs
        val pageWidth = (viewportWidthPx - with(density) { (marginDp * 2).dp.toPx() }).coerceAtLeast(1f)
        // 正文可用高度 = 实测高度 − 状态栏 − 上下 padding(8 + 28) − 2dp 余量
        val pageHeight =
            (
                viewportHeightPx.toFloat() - with(density) { topInsetDp.toPx() } -
                    with(density) { (8 + 28).dp.toPx() } - with(density) { 2.dp.toPx() }
            ).coerceAtLeast(1f)
        val gap = with(density) { 4.dp.toPx() }
        val measureWidth = pageWidth.toInt().coerceAtLeast(1)
        // 实测行盒高度：Compose 渲染的行高不是「行数 × lineHeight」——
        // 首行按字号算，后续行才按行距累加，行距越大理想公式高得越多，
        // 于是每页算出来的内容比实际多，底部空一截（行距越大越明显）。
        // 这里用与正文完全相同的 style 量一行和两行，得到首行高度与每行增量。
        val oneLineHeight =
            textMeasurer
                .measure(text = "测", style = style, constraints = Constraints(maxWidth = measureWidth))
                .size
                .height
        val twoLineHeight =
            textMeasurer
                .measure(text = "测\n测", style = style, constraints = Constraints(maxWidth = measureWidth))
                .size
                .height
        val lineStepPx = (twoLineHeight - oneLineHeight).coerceAtLeast(1)

        fun heightOf(lines: Int): Float = (oneLineHeight + (lines - 1).coerceAtLeast(0) * lineStepPx).toFloat() + gap

        val cacheFile =
            readerCacheFile(
                context,
                readerCacheKey(
                    file,
                    fontSize,
                    lineSpacing,
                    marginDp,
                    viewportWidthPx,
                    viewportHeightPx - with(density) { topInsetDp.toPx() }.toInt(),
                ),
            )
        val cached = withContext(Dispatchers.IO) { readPageCache(cacheFile, paragraphs.size) }
        if (cached != null) {
            val restored = buildPagesFromStarts(paragraphs, cached)
            pageStarts = cached
            pages = restored
            if (restored.isNotEmpty()) {
                val savedPage = prefs.getInt(positionKey, 0)
                val savedRatio = prefs.getFloat(positionKey + "_ratio", -1f)
                val target =
                    when {
                        savedPage in restored.indices -> savedPage
                        savedRatio in 0f..1f -> (savedRatio * (restored.size - 1).coerceAtLeast(1)).toInt()
                        else -> 0
                    }
                pagerState.scrollToPage(target.coerceIn(0, (restored.size - 1).coerceAtLeast(0)))
            }
            layoutDone = true
            return@LaunchedEffect
        }

        // 量高走轻量行数估算（等宽 CJK 只做一次 ceil，混合文本走 breakText，
        // 只有标点落在断行边界时才精确构建 StaticLayout）。整本行数按字号与页宽缓存，
        // 行距变化可直接复用，不必从头排版。
        val textSizePx = with(density) { fontSize.sp.toPx() }
        // 缓存 key 只含影响断行的因素：字号与页宽。行距/边距/主题变化都不需要重算行数。
        val measureCacheKey = "s" + textSizePx.toInt() + "w" + measureWidth
        val heights = FloatArray(paragraphs.size)

        // 先查整本缓存：行距/主题切换时这里直接命中，零次断行
        val cachedLines = lineCache.lines(measureCacheKey, paragraphs.size)
        if (cachedLines != null) {
            for (i in paragraphs.indices) {
                heights[i] =
                    if (paragraphs[i].isEmpty()) {
                        gap * 1.5f
                    } else {
                        heightOf(cachedLines[i])
                    }
            }
        } else {
            val lines = IntArray(paragraphs.size)

            suspend fun measureSlice(
                from: Int,
                to: Int,
            ) {
                // Paint/estimator 不是线程安全的：每条协程自己一份，共享只读的行数缓存
                val estimator =
                    ReaderLineEstimator(
                        TextPaint().apply {
                            typeface = Typeface.SERIF
                            textSize = textSizePx
                            isAntiAlias = true
                        },
                        measureWidth,
                        lineCache,
                        measureCacheKey,
                    )
                for (index in from until to) {
                    lines[index] = estimator.measure(paragraphs[index])
                }
            }

            val sliceCount = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
            var cursor = 0
            var chunk = 120 // 第一块小一点：点开就能看到字
            while (cursor < paragraphs.size) {
                val end = minOf(cursor + chunk, paragraphs.size)
                val step = ((end - cursor) + sliceCount - 1) / sliceCount
                coroutineScope {
                    (0 until sliceCount)
                        .mapNotNull { k ->
                            val from = cursor + k * step
                            if (from >= end) null else async(Dispatchers.Default) { measureSlice(from, minOf(from + step, end)) }
                        }.awaitAll()
                }
                cursor = end
                chunk = 600
            }
            lineCache.store(measureCacheKey, lines)
            for (i in paragraphs.indices) {
                heights[i] =
                    if (paragraphs[i].isEmpty()) {
                        gap * 1.5f
                    } else {
                        heightOf(lines[i])
                    }
            }
        }

        val starts = Paginator.paginate(heights, pageHeight)
        val computed = buildPagesFromStarts(paragraphs, starts)
        pageStarts = starts
        pages = computed
        layoutDone = true

        // 恢复阅读位置优先按整本百分比：换字号后页数会变，只有百分比不会跳错地方
        run {
            val savedRatio = prefs.getFloat(positionKey + "_ratio", -1f)
            val savedPage = prefs.getInt(positionKey, 0)
            val target =
                when {
                    savedRatio in 0f..1f -> (savedRatio * (computed.size - 1).coerceAtLeast(1)).toInt()
                    savedPage in computed.indices -> savedPage
                    else -> 0
                }
            pagerState.scrollToPage(target.coerceIn(0, (computed.size - 1).coerceAtLeast(0)))
        }
        withContext(Dispatchers.IO) { writePageCache(cacheFile, paragraphs.size, starts) }
        PjmLogger.i(TAG_READER, "排版完成: " + file.name + " 段落 " + paragraphs.size + " 页 " + computed.size)
    }

    // 3) 阅读位置落盘（防抖）
    LaunchedEffect(pagerState, pages) {
        if (pages.isNullOrEmpty()) return@LaunchedEffect
        snapshotFlow { pagerState.currentPage }.collectLatest { page ->
            delay(POSITION_SAVE_DEBOUNCE_MS)
            val total = (pages?.size ?: 0).coerceAtLeast(1)
            val ratio = (page.toFloat() / (total - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
            prefs.edit {
                putInt(positionKey, page)
                putFloat(positionKey + "_ratio", ratio)
            }
        }
    }
    // 防抖窗口内退出会丢掉最后一次翻页，因此离开前补写一次
    DisposableEffect(pagerState) {
        onDispose {
            val total = pages?.size ?: 0
            if (total > 0) {
                val page = pagerState.currentPage
                val ratio = (page.toFloat() / (total - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
                prefs.edit {
                    putInt(positionKey, page)
                    putFloat(positionKey + "_ratio", ratio)
                }
            }
        }
    }
    LaunchedEffect(showChrome) {
        if (showChrome) {
            delay(CHROME_HIDE_DELAY_MS)
            showChrome = false
        }
    }
    // 音量键翻页全靠焦点：只有 HorizontalPager 拿到焦点，onPreviewKeyEvent 才收得到按键。
    // 因此请求焦点的时机必须跟着「内容就绪」走：书加载完、分页出结果、以及从目录或设置面板
    // 返回时都重新夺回焦点。若在首帧就请求，那时 pager 还没进入组合，requestFocus 抛出的异常
    // 又会被 runCatching 吞掉，整个阅读过程无人持有焦点，音量键就全被系统音量条吃掉
    // （ModalBottomSheet 关闭后焦点也不一定回得到 pager，同样会让音量键失效）。
    LaunchedEffect(currentBook, pages, showToc, showSettings, bookmarks) {
        if (currentBook == null || pages == null || showToc || showSettings) return@LaunchedEffect
        // pager 往往在同一帧才进入组合：先让出一帧，等它真正挂到节点树上再抢焦点
        withFrameNanos { }
        try {
            focusRequester.requestFocus()
        } catch (e: IllegalStateException) {
            // 极少见：焦点节点还没挂上（布局未完成）。记一条日志，下次 key 变化会再试一次。
            PjmLogger.w(TAG_READER, "阅读器请求焦点失败，本轮音量键翻页不可用", e)
        }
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
        val pageList = pages
        when {
            loadFailed ->
                ReaderMessage(
                    text = stringResource(R.string.reader_load_failed),
                    color = Color(theme.foreground),
                )
            currentBook == null || pageList == null ->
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
                // 章节信息：给顶栏副标题和「上一章/下一章」用
                val chapterIndex by remember(currentBook, currentParagraph) {
                    derivedStateOf { currentBook.chapterIndexAt(currentParagraph) }
                }
                HorizontalPager(
                    state = pagerState,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .focusRequester(focusRequester)
                            .focusable()
                            .onPreviewKeyEvent { event ->
                                // 开关关掉时不消费按键：音量键交回系统调音量（#206）
                                if (!volumeKeyPaging) return@onPreviewKeyEvent false
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (event.key) {
                                    Key.VolumeDown -> {
                                        scope.launch {
                                            pagerState.animateScrollToPage((pagerState.currentPage - 1).coerceAtLeast(0))
                                        }
                                        true
                                    }
                                    Key.VolumeUp -> {
                                        scope.launch {
                                            pagerState.animateScrollToPage(
                                                (pagerState.currentPage + 1).coerceAtMost(pagerState.pageCount - 1),
                                            )
                                        }
                                        true
                                    }
                                    else -> false
                                }
                            }.pointerInput(Unit) {
                                detectTapGestures(
                                    // 长按 = 开始选字：这时不翻页（#205）
                                    onLongPress = { selectionActive.value = true },
                                ) { offset ->
                                    // 有选区时不翻页：用户想把选区拖到行首/行尾、或点一下取消选区时，
                                    // 一次点击就跳页会把刚选中的内容一并弄丢（#205）
                                    if (selectionActive.value || textToolbar.status == TextToolbarStatus.Shown) {
                                        // 这次点击用来取消选区，不再翻页；标记随之清掉
                                        selectionActive.value = false
                                        return@detectTapGestures
                                    }
                                    when {
                                        offset.x < size.width * 0.3f ->
                                            scope.launch {
                                                pagerState.animateScrollToPage((pagerState.currentPage - 1).coerceAtLeast(0))
                                            }
                                        offset.x > size.width * 0.7f ->
                                            scope.launch {
                                                pagerState.animateScrollToPage(
                                                    (pagerState.currentPage + 1).coerceAtMost(pagerState.pageCount - 1),
                                                )
                                            }
                                        // 点中间 = 显示/隐藏工具条
                                        else -> showChrome = !showChrome
                                    }
                                }
                            },
                ) { index ->
                    val page = pageList.getOrNull(index).orEmpty()
                    // 视口高度与内容高度分别测量：内容比视口高时说明这一页放不下，
                    // 提示用户可以页内滚动（#204）
                    var viewportHeight by remember { mutableIntStateOf(0) }
                    var contentHeight by remember { mutableIntStateOf(0) }
                    Box(modifier = Modifier.fillMaxSize()) {
                        // 包一层 SelectionContainer，长按即可选中文字复制
                        SelectionContainer {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .statusBarsPadding()
                                        .padding(start = marginDp.dp, end = marginDp.dp, top = 8.dp, bottom = 28.dp)
                                        // 视口高度（padding 之内）
                                        .onSizeChanged { viewportHeight = it.height },
                            ) {
                                // 段落可能比整页还高（BookLoader 的切分上限 2000 字远大于一页容量）：
                                // 不加滚动时超出部分被 pager 裁掉，读者永远看不到这一段的后半截（#204）。
                                // 这里允许页内上下滑动，保证长段落也能读完。
                                // 注意滚动层不能用 fillMaxSize：滚动内容的最大高度是无穷，
                                // fillMaxSize 会把高度压成 0，整页内容直接消失。
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .verticalScroll(rememberScrollState()),
                                ) {
                                    // 内容高度必须量在滚动内容**里面**：
                                    // 滚动节点自身的高度会被父约束夹到视口高度，量它永远量不出真实内容高度
                                    Column(modifier = Modifier.fillMaxWidth().onSizeChanged { contentHeight = it.height }) {
                                        page.forEach { paragraph ->
                                            Text(
                                                text = paragraph,
                                                style = style,
                                                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (viewportHeight > 0 && contentHeight > viewportHeight) {
                            Text(
                                text = stringResource(R.string.reader_page_scroll_hint),
                                color = Color(theme.foreground).copy(alpha = 0.55f),
                                fontSize = 11.sp,
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp),
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = showChrome, enter = fadeIn(), exit = fadeOut()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        ReaderTopBar(
                            title = currentBook.title?.takeIf { it.isNotBlank() } ?: title,
                            subtitle =
                                currentBook.chapters.getOrNull(chapterIndex)?.title
                                    ?: currentBook.author,
                            bookmarked = currentParagraph in bookmarks,
                            onBack = onBack,
                            onToggleBookmark = { toggleBookmark(currentParagraph) },
                            onOpenToc = { showToc = true },
                            onOpenSettings = { showSettings = true },
                        )
                        Spacer(Modifier.weight(1f))
                        // 底部章节切换：读到长书中段时，翻几百页才能到下一章不现实
                        if (currentBook.chapters.isNotEmpty()) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(Color.Black.copy(alpha = 0.4f))
                                        .navigationBarsPadding()
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // 左右并排的次要动作，走次要档：深色浮层上一块淡主色底
                                // 既区分出按钮边界，又不必依赖白字自己撑对比度。
                                TonalActionButton(
                                    text = stringResource(R.string.reader_prev_chapter),
                                    enabled = chapterIndex > 0,
                                    onClick = {
                                        val prev = currentBook.chapters.getOrNull(chapterIndex - 1) ?: return@TonalActionButton
                                        scope.launch {
                                            pagerState.scrollToPage(paragraphToPage(pageStarts, prev.startParagraph))
                                        }
                                    },
                                )
                                TonalActionButton(
                                    text = stringResource(R.string.reader_next_chapter),
                                    enabled = chapterIndex < currentBook.chapters.lastIndex,
                                    onClick = {
                                        val next = currentBook.chapters.getOrNull(chapterIndex + 1) ?: return@TonalActionButton
                                        scope.launch {
                                            pagerState.scrollToPage(paragraphToPage(pageStarts, next.startParagraph))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                // 页码/百分比常显：不用唤出工具条也能看到读到哪
                Text(
                    text =
                        (pagerState.currentPage + 1).toString() + " / " + pageList.size +
                            "  ·  " + percentOf(pagerState.currentPage, pageList.size) + "%" +
                            if (currentBook.truncated) "  ·  " + stringResource(R.string.reader_truncated) else "",
                    color = Color(theme.foreground).copy(alpha = 0.5f),
                    fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 10.dp),
                )
            }
        }
    }

    if (!layoutDone && currentBook != null && pages == null) {
        // 排版进行中：页面底部给一句明确提示，避免只看到页码不动以为卡住
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Text(
                text = stringResource(R.string.viewer_text_paginating),
                color = Color(theme.foreground).copy(alpha = 0.55f),
                fontSize = 11.sp,
                modifier = Modifier.padding(bottom = 40.dp),
            )
        }
    }

    if (showSettings) {
        ReaderSettingsSheet(
            fontSize = fontSize,
            lineSpacing = lineSpacing,
            marginDp = marginDp,
            themeIndex = themeIndex,
            volumeKeyPaging = volumeKeyPaging,
            onVolumeKeyPaging = {
                volumeKeyPaging = it
                prefs.edit { putBoolean(PREF_VOLUME_KEY_PAGING, it) }
            },
            onFontSize = {
                fontSize = it
                prefs.edit { putFloat("font_size", it) }
            },
            onLineSpacing = {
                lineSpacing = it
                prefs.edit { putFloat("line_spacing", it) }
            },
            onMargin = {
                marginDp = it
                prefs.edit { putInt("margin_dp", it) }
            },
            onTheme = {
                themeIndex = it
                prefs.edit { putInt("theme_index", it) }
            },
            onReset = {
                fontSize = 17f
                lineSpacing = 1.8f
                marginDp = 18
                themeIndex = 0
                prefs.edit {
                    putFloat("font_size", 17f)
                    putFloat("line_spacing", 1.8f)
                    putInt("margin_dp", 18)
                    putInt("theme_index", 0)
                }
            },
            onDismiss = { showSettings = false },
        )
    }

    if (showToc && currentBook != null) {
        ReaderTocSheet(
            chapters = currentBook.chapters,
            bookmarks = bookmarks.sorted(),
            currentParagraph = currentParagraph,
            pageStarts = pageStarts,
            pageCount = (pages?.size ?: 1).coerceAtLeast(1),
            onJumpToParagraph = { paragraph ->
                showToc = false
                scope.launch { pagerState.scrollToPage(paragraphToPage(pageStarts, paragraph)) }
            },
            onToggleBookmark = { toggleBookmark(it) },
            onDismiss = { showToc = false },
        )
    }
}
// ---------------- 子组件 ----------------

@Composable
private fun ReaderTopBar(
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
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                text = title,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.65f),
                    style = MaterialTheme.typography.labelSmall,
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
private fun ReaderLoading(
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
private fun ReaderMessage(
    text: String,
    color: Color,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = text, color = color.copy(alpha = 0.75f), fontSize = 13.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderTocSheet(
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
private fun SheetTab(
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
private fun ReaderSettingsSheet(
    fontSize: Float,
    lineSpacing: Float,
    marginDp: Int,
    themeIndex: Int,
    volumeKeyPaging: Boolean,
    onFontSize: (Float) -> Unit,
    onLineSpacing: (Float) -> Unit,
    onMargin: (Int) -> Unit,
    onTheme: (Int) -> Unit,
    onVolumeKeyPaging: (Boolean) -> Unit,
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
            Spacer(Modifier.height(4.dp))
            TextActionButton(
                text = stringResource(R.string.reader_reset_layout),
                onClick = onReset,
            )
        }
    }
}

@Composable
private fun StepperRow(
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

// ---------------- 分页缓存 ----------------

/**
 * 分页结果：段落起始下标 → 每页的段落切片。
 */
private fun buildPagesFromStarts(
    paragraphs: List<String>,
    starts: List<Int>,
): List<List<String>> {
    if (starts.isEmpty()) return listOf(emptyList())
    val result = ArrayList<List<String>>(starts.size)
    starts.forEachIndexed { i, start ->
        val end = if (i + 1 < starts.size) starts[i + 1] else paragraphs.size
        val from = start.coerceIn(0, paragraphs.size)
        val to = end.coerceIn(from, paragraphs.size)
        result.add(paragraphs.subList(from, to).toList())
    }
    if (result.isEmpty()) result.add(emptyList())
    return result
}

/**
 * 段落下标 → 页下标，用于章节跳转。对页起始点做二分，复杂度 O(log n)。
 */
private fun paragraphToPage(
    starts: List<Int>,
    paragraphIndex: Int,
): Int = Paginator.pageOf(starts, paragraphIndex)

private fun percentOf(
    page: Int,
    total: Int,
): Int = if (total <= 0) 0 else ((page + 1) * 100 / total).coerceIn(0, 100)

private fun uniqueKeys(bases: List<String>): List<String> {
    val seen = HashMap<String, Int>(bases.size)
    return bases.map { base ->
        val count = (seen[base] ?: 0) + 1
        seen[base] = count
        if (count == 1) base else base + "#" + count
    }
}

/**
 * 书籍的稳定键：路径 → SHA-256 前 8 字节十六进制。
 *
 * 不用 `String.hashCode()`：它只有 32 位，库到万级时按生日问题碰撞概率已约 2%，
 * 两本书撞键就会共用阅读进度与书签集合，表现为打开 A 书跳到 B 书的位置。
 */
private fun readerFileKey(path: String): String {
    val digest =
        java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(path.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(16)
    for (i in 0 until 8) {
        val v = digest[i].toInt() and 0xFF
        sb.append("0123456789abcdef"[v ushr 4])
        sb.append("0123456789abcdef"[v and 0x0F])
    }
    return sb.toString()
}

private fun readerCacheKey(
    file: File,
    fontSize: Float,
    lineSpacing: Float,
    marginDp: Int,
    widthDp: Int,
    heightDp: Int,
): String =
    listOf(
        "v7",
        readerFileKey(file.absolutePath),
        file.length(),
        file.lastModified(),
        fontSize,
        lineSpacing,
        marginDp,
        widthDp,
        heightDp,
    ).joinToString("-")

private fun readerCacheFile(
    context: android.content.Context,
    key: String,
): File {
    val dir = File(context.cacheDir, "reader_pages").apply { mkdirs() }
    // file.length()/lastModified() 已能区分绝大多数书，但 hashCode 只有 32 位，
    // 两本书参数撞 hash 且段落数相同会读错页边界。这里复用 readerFileKey 的 SHA-256：
    // 文件名仍是定长十六进制，缓存读取只校验段落数，不会把错误边界当成有效缓存。
    val digest =
        java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(16)
    for (i in 0 until 8) {
        val v = digest[i].toInt() and 0xFF
        sb.append("0123456789abcdef"[v ushr 4])
        sb.append("0123456789abcdef"[v and 0x0F])
    }
    return File(dir, "v7-" + sb.toString() + ".pag")
}

/** 只保留当前排版版本的 .pag 缓存，其余版本的文件不会被读取，启动时清掉以免占空间。 */
private fun cleanStalePageCaches(context: android.content.Context) {
    val dir = File(context.cacheDir, "reader_pages")
    if (!dir.isDirectory) return
    dir.listFiles()?.forEach { file ->
        if (!file.name.startsWith("v7-")) runCatching { file.delete() }
    }
}

private fun readPageCache(
    file: File,
    paragraphCount: Int,
): List<Int>? {
    if (!file.exists()) return null
    return runCatching {
        val lines = file.readLines()
        if (lines.size < 2) return null
        if (lines[0].toIntOrNull() != paragraphCount) return null
        if (lines[1].isBlank()) return null
        lines[1].split(',').mapNotNull { it.toIntOrNull() }.takeIf { it.isNotEmpty() }
    }.getOrNull()
}

private fun writePageCache(
    file: File,
    paragraphCount: Int,
    starts: List<Int>,
) {
    runCatching {
        val dir = file.parentFile ?: return@runCatching
        // 只保留最近 40 本，避免缓存无限增长
        dir.listFiles()?.let { files ->
            if (files.size > 40) files.sortedBy { it.lastModified() }.take(files.size - 40).forEach { it.delete() }
        }
        file.writeText(paragraphCount.toString() + "\n" + starts.joinToString(",") + "\n")
    }
}
