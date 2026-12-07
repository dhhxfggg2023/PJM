package com.dhhxfggg.pjm.ui.screen

import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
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
import androidx.compose.ui.text.style.TextIndent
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
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.StagedProgressBar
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
import kotlinx.coroutines.yield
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
 * 翻页方式。
 *
 * 目前只放出两档真实可用的手感：瞬时与滑动。
 *
 * ### 为什么没有「仿真翻页」
 * 纸书翻卷效果需要用双页位图预渲染 + 曲线折叠遮罩 + 实时阴影自己实现，
 * 是独立的一块工作量。在它真正做出来之前**不放进选项**——
 * 给用户一个叫「仿真」但实际只是普通平移动画的选项，比没有这个选项更糟。
 * 等实现完成后再作为第三档放出（[PageTurnMode] 已预留扩展位）。
 */
internal enum class PageTurnMode(
    @androidx.annotation.StringRes val labelRes: Int,
) {
    /** 瞬时切换：无任何动画，最省电，翻页最快 */
    Instant(R.string.reader_page_turn_instant),

    /** 滑动：左右拖动跟手，松手吸附到相邻页 */
    Slide(R.string.reader_page_turn_slide),
    ;

    companion object {
        fun fromName(name: String?): PageTurnMode = entries.firstOrNull { it.name == name } ?: Slide
    }
}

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

    // 渲染用样式 = 测量样式 + 首行缩进。
    //
    // 首行缩进只把每段第一行的**起点**右移，不改变行数与行高，
    // 因此分页测量继续用不带缩进的 [style]（改缩进不会触发整本重排）。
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

    // 2) 分页：字号/行距/边距/屏幕尺寸/可用高度任一变化都重排（带防抖）
    //
    // 刻意**不含** indentEm：首行缩进是段落级属性，只把每段第一行的**起点**右移，
    // 行数与每行高度都不变 —— 把它放进 key 会让用户改缩进时整本白重排一遍。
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
        pageCount = null
        layoutDone = false
        layoutProgress = 0f
        firstPagesReady = false

        val paragraphs = document.paragraphs
        val pageWidth = (viewportWidthPx - with(density) { (marginDp * 2).dp.toPx() }).coerceAtLeast(1f)
        // 正文可用高度 = 实测高度 − 状态栏 − 顶栏 − 下 padding(28) − 2dp 余量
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
            // 第一块小一点：几 MB 的书也要「点开就能看到字」。
            // 实测这一块（120 段）在常见手机上约十几毫秒，用户感知不到等待。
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
                // 旧实现把所有段落量完才一次性 paginate，一本 5 MB 的书要等好几秒，
                // 期间界面上只有一句「排版中」。块大小（120 → 600）本来就是按「先快出字」
                // 设计的，但结果被压在循环外，等于白分块。
                //
                // 现在每块结束就只对 [0, cursor) 这段算一次页边界并发布：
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
            loadFailed ->
                ReaderMessage(
                    text = stringResource(R.string.reader_load_failed),
                    color = Color(theme.foreground),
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
                    // 这是「几 MB 文本也流畅」的关键 —— 旧实现预先给每页 toList() 一份副本，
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
                                        // 与标题叠在一起（实测表现为「note.txt」和正文首段糊成一团）。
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
    // 大书的排版要一两秒，旧实现只有一句静态的「排版中」—— 用户无法区分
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
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            // 标题与副标题必须显式排布：中文字形比西文高，靠 Text 默认行高时
            // 两行会贴到一起（实测标题压在副标题上，看起来像两个字符串糊成一团）。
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
 * 取出第 [pageIndex] 页的段落视图。
 *
 * 返回的是 `subList` 视图而不是副本：一本书有几千页时，预先给每页建副本
 * 会在打开瞬间产生几千个 List 与整本字符串引用复制，直接卡住首帧。
 * 视图只在本次组合内被读取，不持有跨帧引用，因此不用担心底层 List 变化。
 */
private fun pageSlice(
    paragraphs: List<String>,
    starts: List<Int>,
    pageIndex: Int,
): List<String> {
    if (starts.isEmpty()) return emptyList()
    val from = starts.getOrNull(pageIndex) ?: return emptyList()
    val to = starts.getOrNull(pageIndex + 1) ?: paragraphs.size
    val safeFrom = from.coerceIn(0, paragraphs.size)
    val safeTo = to.coerceIn(safeFrom, paragraphs.size)
    return paragraphs.subList(safeFrom, safeTo)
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
        "v8",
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
    return File(dir, "v8-" + sb.toString() + ".pag")
}

/** 只保留当前排版版本的 .pag 缓存，其余版本的文件不会被读取，启动时清掉以免占空间。 */
private fun cleanStalePageCaches(context: android.content.Context) {
    val dir = File(context.cacheDir, "reader_pages")
    if (!dir.isDirectory) return
    dir.listFiles()?.forEach { file ->
        if (!file.name.startsWith("v8-")) runCatching { file.delete() }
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
