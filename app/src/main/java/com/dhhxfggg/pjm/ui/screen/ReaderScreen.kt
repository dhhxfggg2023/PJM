package com.dhhxfggg.pjm.ui.screen

import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.dhhxfggg.pjm.domain.reader.Paginator
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.StagedProgressBar
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File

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

/** 阅读位置落盘的防抖窗口：翻页很密时不必每页写一次 SharedPreferences */
private const val POSITION_SAVE_DEBOUNCE_MS = 400L

/** 字号/行距/边距连点的合并窗口：等手停下来再整本重排 */
private const val LAYOUT_DEBOUNCE_MS = 150L

/** 工具条自动隐藏延迟 */
private const val CHROME_HIDE_DELAY_MS = 2800L

/**
 * 顶栏高度。
 *
 * 顶栏是半透明浮层，压在正文之上；正文与**分页高度计算**都必须扣掉这块，
 * 两处用同一个常量才不会出现「正文透到顶栏下面」或「每页底部空一截」。
 * 值 = 图标按钮 44dp + 顶栏上下 padding 各 2dp。
 */
private val READER_TOP_BAR_HEIGHT = 48.dp

private const val TAG_READER = "Reader"

/** 音量键翻页开关的存储键（全局设置，不按书区分） */
private const val PREF_VOLUME_KEY_PAGING = "volume_key_paging"

/** 翻页方式的存储键 */
private const val PREF_PAGE_TURN = "page_turn_mode"

/** 首行缩进（以 em 为单位）的存储键 */
private const val PREF_INDENT = "paragraph_indent_em"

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
    // 加载失败的原因（null = 没失败）。
    //
    // 记原因而不只是一个布尔，是为了给出**不同的下一步动作**：
    // 「格式不支持」该换应用，「文件损坏」该重新拿，「有 DRM」换应用也没用。
    var loadFailure by remember(file.absolutePath) { mutableStateOf<BookLoadFailure?>(null) }
    // 可用视口尺寸：直接量根容器，而不是读 Configuration（分屏/悬浮窗下 Configuration 会偏大）
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    // 页数（null = 还没排完）。
    //
    // 这里刻意**只存页数**，不存 List<List<String>>：
    // 一本 5 MB 的中文 txt 约 1.2 万段、几千页，预先切片要给每页都建一个 List 副本，
    // 一次性就是几千次分配 + 整本字符串引用复制 —— 与「几 MB 文本也要流畅」直接冲突。
    // 真正的页内容在渲染时用 pageStarts 现切（subList，零拷贝），见 renderPage。
    var pageCount by remember(file.absolutePath) { mutableStateOf<Int?>(null) }
    // 每页起始段落下标：章节跳转、当前章判定都要靠它把「页」映射回「段落」
    var pageStarts by remember(file.absolutePath) { mutableStateOf<List<Int>>(emptyList()) }
    var layoutDone by remember(file.absolutePath) { mutableStateOf(false) }
    // 排版进度（0~1）。不只是一句「排版中」：几 MB 的书要排一两秒，
    // 没有百分比的静态提示无法区分「在动」与「卡死」。
    var layoutProgress by remember(file.absolutePath) { mutableFloatStateOf(0f) }
    // 首页是否已可读：渐进发布让大书能立刻看到字，但整本仍在后台继续排，
    // 这两个状态要分开显示，用户才知道「已经能读」和「还在算」。
    var firstPagesReady by remember(file.absolutePath) { mutableStateOf(false) }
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
    // 翻页方式：默认滑动（最不容易误触，也最接近大多数人的肌肉记忆）
    var pageTurnMode by remember {
        mutableStateOf(PageTurnMode.fromName(prefs.getString(PREF_PAGE_TURN, null)))
    }
    // 首行缩进（em）：中文小说默认缩进两字；设 0 则顶格排版
    var indentEm by remember { mutableIntStateOf(prefs.getInt(PREF_INDENT, 2)) }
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
    val pagerState = rememberPagerState(0) { (pageCount ?: 1).coerceAtLeast(1) }
    val theme = READER_THEMES[themeIndex.coerceIn(0, READER_THEMES.size - 1)]
    val topInsetDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // 当前页起始段落：章节判定与书签定位都以段落为准，页码会随字号变化而段落不会
    val currentParagraph by remember(pageStarts, pagerState) {
        derivedStateOf { pageStarts.getOrNull(pagerState.currentPage) ?: 0 }
    }

    // 1) 解析：格式识别 + 章节识别 + 编码判定都在 IO 线程完成
    LaunchedEffect(file.absolutePath) {
        cleanStalePageCaches(context)
        val loaded = withContext(Dispatchers.IO) { BookLoader.loadWithReason(file) }
        when (loaded) {
            is BookLoadResult.Success -> {
                book = loaded.book
                loadFailure = null
            }
            is BookLoadResult.Failure -> {
                book = null
                loadFailure = loaded.reason
            }
        }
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

    // 渲染用样式 = 测量样式 + 首行缩进。
    //
    // ### 首行缩进会改变行数
    //
    // Android 的排版对首行缩进是**减宽**，不是「右移起点」：
    // `StaticLayout` 里 `firstWidth -= sp[i].getLeadingMargin(true)`，
    // 第一行的可用宽度因此少了缩进那么多 —— 段落可能因此多占一行。
    //
    // 所以分页测量必须把缩进算进去（见下面的 firstLineIndentPx），
    // 否则分页会算得偏乐观：每页底部溢出一点，最后一段被顶到可视区外。
    //
    // 中文小说惯例是缩进两字，所以按当前字号换算成 sp，而不是固定 dp ——
    // 字号调大时缩进跟着变大，才对得上「两字」的视觉宽度。
    val paragraphStyle =
        remember(style, indentEm) {
            if (indentEm <= 0) {
                style
            } else {
                style.copy(textIndent = TextIndent(firstLine = (indentEm * fontSize).sp))
            }
        }

    // 2) 分页：字号/行距/边距/屏幕尺寸/可用高度/首行缩进任一变化都重排（带防抖）
    //
    // 含 indentEm：首行缩进会减少首行可用宽度，从而改变段落行数。
    // 不含它的话，改缩进后分页边界与实际排版对不上。
    LaunchedEffect(
        currentBook,
        fontSize,
        lineSpacing,
        marginDp,
        viewportWidthPx,
        viewportHeightPx,
        topInsetDp,
        indentEm,
    ) {
        val document = currentBook ?: return@LaunchedEffect
        if (viewportHeightPx <= 0 || viewportWidthPx <= 0) return@LaunchedEffect
        delay(LAYOUT_DEBOUNCE_MS)
        pageCount = null
        layoutDone = false
        layoutProgress = 0f
        firstPagesReady = false

        val paragraphs = document.paragraphs
        val pageWidth = (viewportWidthPx - with(density) { (marginDp * 2).dp.toPx() }).coerceAtLeast(1f)
        // 正文可用高度 = 视口高度 − 状态栏 − 顶栏 − 下 padding(28) − 2dp 余量
        //   顶栏必须扣：它是浮层，正文为它让出了 READER_TOP_BAR_HEIGHT（见渲染处的 padding）。
        //   这里若不扣，分页会按「整屏都能放字」计算，每页末尾那几行就被顶栏盖住。
        val pageHeight =
            (
                viewportHeightPx.toFloat() - with(density) { topInsetDp.toPx() } -
                    with(density) { READER_TOP_BAR_HEIGHT.toPx() } -
                    with(density) { 28.dp.toPx() } - with(density) { 2.dp.toPx() }
            ).coerceAtLeast(1f)
        val gap = with(density) { 4.dp.toPx() }
        val measureWidth = pageWidth.toInt().coerceAtLeast(1)
        // 行盒高度必须现量：Compose 渲染的行高不是「行数 × lineHeight」——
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
                    indentEm,
                ),
            )
        val cached = withContext(Dispatchers.IO) { readPageCache(cacheFile, paragraphs.size) }
        if (cached != null) {
            pageStarts = cached
            pageCount = cached.size.coerceAtLeast(1)
            if (cached.isNotEmpty()) {
                val savedPage = prefs.getInt(positionKey, 0)
                val savedRatio = prefs.getFloat(positionKey + "_ratio", -1f)
                val target =
                    when {
                        savedPage in cached.indices -> savedPage
                        savedRatio in 0f..1f -> (savedRatio * (cached.size - 1).coerceAtLeast(1)).toInt()
                        else -> 0
                    }
                pagerState.scrollToPage(target.coerceIn(0, (cached.size - 1).coerceAtLeast(0)))
            }
            layoutDone = true
            layoutProgress = 1f
            firstPagesReady = true
            return@LaunchedEffect
        }

        // 量高走轻量行数估算（等宽 CJK 只做一次 ceil，混合文本走 breakText，
        // 只有标点落在断行边界时才精确构建 StaticLayout）。整本行数按字号与页宽缓存，
        // 行距变化可直接复用，不必从头排版。
        val textSizePx = with(density) { fontSize.sp.toPx() }
        // 缓存 key 只含影响断行的因素：字号、页宽、首行缩进。
        // 行距/边距/主题变化都不需要重算行数。
        //
        // 缩进**必须**进 key：首行缩进会减少首行可用宽度，从而改变行数。
        // 不进的话，用户改了缩进后拿到的还是「按无缩进算的行数」，
        // 每页底部会溢出一点，页码与实际内容也对不上。
        val measureCacheKey = "s" + textSizePx.toInt() + "w" + measureWidth + "i" + indentEm
        // 首行缩进的像素宽度：Android 对首行缩进是**减宽**
        // （StaticLayout: firstWidth -= getLeadingMargin(true)），不是右移起点。
        val firstLineIndentPx =
            if (indentEm > 0) {
                with(density) { (indentEm * fontSize).sp.toPx().toInt() }
            } else {
                0
            }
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
                        firstLineIndentPx,
                    )
                for (index in from until to) {
                    lines[index] = estimator.measure(paragraphs[index])
                }
            }

            val sliceCount = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
            var cursor = 0
            // 第一块小一点：几 MB 的书也要「点开就能看到字」。
            // 120 段是几十毫秒级的开销，用户感知不到等待。
            var chunk = 120
            var published = 0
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

                // ### 渐进发布：量完一块就把「已排好的部分」交给界面
                //
                // 把所有段落量完才一次性 paginate，一本 5 MB 的书要等好几秒，
                // 期间界面上只有一句「排版中」。块大小（120 → 600）本来就是按「先快出字」
                // 设计的，结果被压在循环外就白分块了。
                //
                // 所以每块结束就只对 [0, cursor) 这段算一次页边界并发布：
                // 源文件不变、分段不变，前面已算出的页边界在后面只会被**追加**，
                // 不会因为继续量后面的段落而改变 —— 所以中途发布是安全的。
                if (cursor < paragraphs.size) {
                    for (i in published until cursor) {
                        heights[i] =
                            if (paragraphs[i].isEmpty()) {
                                gap * 1.5f
                            } else {
                                heightOf(lines[i])
                            }
                    }
                    published = cursor
                    val partialStarts = Paginator.paginate(heights.copyOf(cursor), pageHeight)
                    if (partialStarts.isNotEmpty()) {
                        pageStarts = partialStarts
                        pageCount = partialStarts.size
                        layoutDone = true
                        // 第一批页已经能读了 —— 用户此刻就可以开始看
                        firstPagesReady = true
                    }
                    layoutProgress = (cursor.toFloat() / paragraphs.size).coerceIn(0f, 0.99f)
                    // 让出一帧：渐进发布期间界面要能刷新，不能让 IO 协程独占
                    yield()
                }
            }
            lineCache.store(measureCacheKey, lines)
            // 补齐最后一块的高度（渐进发布只在循环内补到 cursor，最后一块没走那条分支）
            for (i in published until paragraphs.size) {
                heights[i] =
                    if (paragraphs[i].isEmpty()) {
                        gap * 1.5f
                    } else {
                        heightOf(lines[i])
                    }
            }
        }

        val starts = Paginator.paginate(heights, pageHeight)
        pageStarts = starts
        pageCount = starts.size.coerceAtLeast(1)
        layoutDone = true
        layoutProgress = 1f

        // 恢复阅读位置优先按整本百分比：换字号后页数会变，只有百分比不会跳错地方
        run {
            val savedRatio = prefs.getFloat(positionKey + "_ratio", -1f)
            val savedPage = prefs.getInt(positionKey, 0)
            val pageTotal = starts.size.coerceAtLeast(1)
            val target =
                when {
                    savedRatio in 0f..1f -> (savedRatio * (pageTotal - 1).coerceAtLeast(1)).toInt()
                    savedPage in 0 until pageTotal -> savedPage
                    else -> 0
                }
            pagerState.scrollToPage(target.coerceIn(0, pageTotal - 1))
        }
        withContext(Dispatchers.IO) { writePageCache(cacheFile, paragraphs.size, starts) }
        PjmLogger.i(TAG_READER, "排版完成: " + file.name + " 段落 " + paragraphs.size + " 页 " + starts.size)
    }

    // 3) 阅读位置落盘（防抖）
    LaunchedEffect(pagerState, pageCount) {
        if (pageCount == null) return@LaunchedEffect
        snapshotFlow { pagerState.currentPage }.collectLatest { page ->
            delay(POSITION_SAVE_DEBOUNCE_MS)
            val total = (pageCount ?: 0).coerceAtLeast(1)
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
            val total = pageCount ?: 0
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
    LaunchedEffect(currentBook, pageCount, showToc, showSettings, bookmarks) {
        if (currentBook == null || pageCount == null || showToc || showSettings) return@LaunchedEffect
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
        // 页内容不再预切片：渲染时用 pageStarts 现切（subList 零拷贝）
        val book = currentBook
        when {
            loadFailure != null ->
                ReaderMessage(
                    text = stringResource(readerFailureMessageRes(loadFailure!!)),
                    color = Color(theme.foreground),
                    actionText = stringResource(R.string.reader_open_with_other_app),
                    onAction = {
                        FileUtils.openFileWithSystemApp(context, file)
                    },
                )
            currentBook == null || pageCount == null ->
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
                // 总页数（页脚与进度条共用；只存 Int，不持有页内容副本）
                val totalPages = (pageCount ?: 1).coerceAtLeast(1)
                // 章节信息：给顶栏副标题和「上一章/下一章」用
                val chapterIndex by remember(currentBook, currentParagraph) {
                    derivedStateOf { currentBook.chapterIndexAt(currentParagraph) }
                }
                // 三档翻页共用同一个跳页入口：
                //  - 瞬时：scrollToPage（无动画，立刻落位）
                //  - 滑动/仿真：animateScrollToPage（带位移动画）
                // 仿真与瞬时都禁止手指拖动——仿真要的是「翻」而不是「拖」，
                // 瞬时若允许拖动，松手后的吸附动画又变成动效，与「瞬时」自相矛盾。
                val turnTo: (Int) -> Unit =
                    remember(pageTurnMode, pagerState) {
                        { target ->
                            val clamped = target.coerceIn(0, (pagerState.pageCount - 1).coerceAtLeast(0))
                            if (clamped != pagerState.currentPage) {
                                scope.launch {
                                    if (pageTurnMode == PageTurnMode.Instant) {
                                        pagerState.scrollToPage(clamped)
                                    } else {
                                        pagerState.animateScrollToPage(clamped)
                                    }
                                }
                            }
                        }
                    }
                HorizontalPager(
                    state = pagerState,
                    // 只有「滑动」档允许手指拖动翻页
                    userScrollEnabled = pageTurnMode == PageTurnMode.Slide,
                    // ### 翻页手感：默认值对阅读器来说太"沉"
                    //
                    // Pager 的默认行为是：位移必须超过**页宽的一半**才判定翻页，
                    // 而且松手后没有惯性滑行 —— 只是弹到最近一页。
                    // 读小说时翻页是最高频的动作，半页的行程意味着每次都要大幅度挥手指，
                    // 「费劲」正是这么来的。
                    //
                    // 这里做四处调整：
                    // 1. snapPositionalThreshold 降到 0.18：轻微一划就能翻过去；
                    // 2. 速度阈值降低，快速轻扫也能触发；
                    // 3. 用 exponentialDecay 做真实惯性：松手后按甩动速度继续滑行，
                    //    然后自然吸附到页边界（纸张的"惯性"感）；
                    // 4. 吸附距离限制为 1 页：避免快速甩动时一翻好几页，跳到读者没准备好的位置。
                    flingBehavior =
                        PagerDefaults.flingBehavior(
                            state = pagerState,
                            pagerSnapDistance = PagerSnapDistance.atMost(1),
                            // 低摩擦指数：越小滑得越远。默认 friction 对翻页偏"粘"，
                            // 0.6 左右的手感接近纸质书甩一页。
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
                                // 开关关掉时不消费按键：音量键交回系统调音量（#206）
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
                            }.pointerInput(pageTurnMode) {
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
                                        offset.x < size.width * 0.3f -> turnTo(pagerState.currentPage - 1)
                                        offset.x > size.width * 0.7f -> turnTo(pagerState.currentPage + 1)
                                        // 点中间 = 显示/隐藏工具条
                                        else -> showChrome = !showChrome
                                    }
                                }
                            },
                ) { index ->
                    // 现切本页段落：subList 只建视图不复制内容，滚动/翻页时不会产生新字符串列表。
                    // 这是「几 MB 文本也流畅」的关键 —— 预先给每页 toList() 一份副本，
                    // 一本长书几千页就是几千次分配。
                    val page = pageSlice(book.paragraphs, pageStarts, index)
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
                                        // 顶栏是半透明浮层（压在正文之上），正文必须为它让出高度：
                                        // 只留 statusBarsPadding 时，正文第一行会**透出到顶栏下面**，
                                        // 与标题叠在一起（表现是文件名和正文首段糊成一团）。
                                        // 这里按顶栏实际高度（图标 44dp + 上下 2dp padding）预留。
                                        .padding(
                                            start = marginDp.dp,
                                            end = marginDp.dp,
                                            top = READER_TOP_BAR_HEIGHT,
                                            bottom = 28.dp,
                                        )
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
                                                style = paragraphStyle,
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
                        (pagerState.currentPage + 1).toString() + " / " + totalPages +
                            "  ·  " + percentOf(pagerState.currentPage, totalPages) + "%" +
                            if (currentBook.truncated) "  ·  " + stringResource(R.string.reader_truncated) else "",
                    color = Color(theme.foreground).copy(alpha = 0.5f),
                    fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 10.dp),
                )
            }
        }
    }

    // 排版进度提示。
    //
    // 大书的排版要一两秒，只有一句静态的「排版中」时用户无法区分
    // 「正在算」和「已经卡死」。这里给真实百分比，并用**分阶段**进度条表示
    // 「先能读首页 → 再排完整本」这两个阶段：第一阶段完成时页面已经可以正常阅读。
    if (!layoutDone && currentBook != null && pageCount == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Column(
                modifier = Modifier.padding(bottom = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text =
                        if (firstPagesReady) {
                            stringResource(R.string.reader_layout_remaining)
                        } else {
                            stringResource(R.string.viewer_text_paginating)
                        },
                    color = Color(theme.foreground).copy(alpha = 0.55f),
                    fontSize = 11.sp,
                )
                Spacer(Modifier.height(8.dp))
                StagedProgressBar(
                    progress = layoutProgress,
                    // 两段边界：0.5 之前算「出首页」，之后算「排剩余部分」。
                    // 首页实际排得很快（先发布 120 段），所以前半段几乎瞬时完成 ——
                    // 用户看到第一段立刻点亮，就知道功能是活的。
                    stages = remember { listOf(0.5f, 1f) },
                    modifier = Modifier.width(160.dp),
                )
            }
        }
    }

    if (showSettings) {
        ReaderSettingsSheet(
            fontSize = fontSize,
            lineSpacing = lineSpacing,
            marginDp = marginDp,
            themeIndex = themeIndex,
            volumeKeyPaging = volumeKeyPaging,
            indentEm = indentEm,
            pageTurnMode = pageTurnMode,
            onVolumeKeyPaging = {
                volumeKeyPaging = it
                prefs.edit { putBoolean(PREF_VOLUME_KEY_PAGING, it) }
            },
            onIndent = {
                indentEm = it
                prefs.edit { putInt(PREF_INDENT, it) }
            },
            onPageTurnMode = {
                pageTurnMode = it
                prefs.edit { putString(PREF_PAGE_TURN, it.name) }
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
                indentEm = 2
                prefs.edit {
                    putFloat("font_size", 17f)
                    putFloat("line_spacing", 1.8f)
                    putInt("margin_dp", 18)
                    putInt("theme_index", 0)
                    putInt(PREF_INDENT, 2)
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
            pageCount = (pageCount ?: 1).coerceAtLeast(1),
            onJumpToParagraph = { paragraph ->
                showToc = false
                scope.launch { pagerState.scrollToPage(paragraphToPage(pageStarts, paragraph)) }
            },
            onToggleBookmark = { toggleBookmark(it) },
            onDismiss = { showToc = false },
        )
    }
}

/**
 * 加载失败原因对应的文案。
 *
 * 每种原因给一句「用户接下来该做什么」，而不是只描述发生了什么。
 * 合成一句「打不开」时，用户无法判断该换应用、该重下、还是该找没加密的版本。
 */
private fun readerFailureMessageRes(reason: BookLoadFailure): Int =
    when (reason) {
        BookLoadFailure.UNSUPPORTED_FORMAT -> R.string.reader_fail_unsupported_format
        BookLoadFailure.FILE_UNREADABLE -> R.string.reader_fail_unreadable
        BookLoadFailure.CORRUPTED -> R.string.reader_fail_corrupted
        BookLoadFailure.DRM_PROTECTED -> R.string.reader_fail_drm
        BookLoadFailure.FIXED_LAYOUT -> R.string.reader_fail_fixed_layout
        BookLoadFailure.DECODE_FAILED -> R.string.reader_fail_decode
    }
