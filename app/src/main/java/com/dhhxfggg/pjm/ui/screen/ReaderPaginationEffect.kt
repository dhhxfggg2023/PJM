package com.dhhxfggg.pjm.ui.screen

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhhxfggg.pjm.domain.reader.BookDocument
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 阅读器分页副作用：局部窗口先发布、后台多核全书精确排版并无缝替换。
 *
 * 从 ReaderScreen 拆出；所有可变状态经 [MutableState] 显式传入，
 * 便于在不改变 Compose 重组与取消语义的前提下独立维护。
 */
@Suppress("LongParameterList")
@Composable
internal fun ReaderPaginationEffect(
    file: File,
    context: Context,
    density: Density,
    currentBook: BookDocument?,
    fontSize: Float,
    lineSpacing: Float,
    paragraphSpacingDp: Int,
    marginDp: Int,
    viewportWidthPx: Int,
    viewportHeightPx: Int,
    topInsetDp: Dp,
    bottomInsetDp: Dp,
    indentEm: Int,
    fontFamily: ReaderFontFamily,
    pageTurnMode: PageTurnMode,
    anchorGeneration: Int,
    headingIndices: Set<Int>,
    baseBodyStyle: TextStyle,
    headingStyle: TextStyle,
    lineCache: ReaderLineCache,
    textMeasurer: TextMeasurer,
    pagerState: PagerState,
    lazyListState: LazyListState,
    layoutState: MutableState<PaginatedLayout?>,
    anchorRequestState: MutableState<Int?>,
    currentParagraphState: State<Int>,
) {
    LaunchedEffect(
        currentBook,
        fontSize,
        lineSpacing,
        paragraphSpacingDp,
        marginDp,
        viewportWidthPx,
        viewportHeightPx,
        topInsetDp,
        bottomInsetDp,
        indentEm,
        fontFamily,
        pageTurnMode,
        anchorGeneration,
    ) {
        val document = currentBook ?: return@LaunchedEffect
        if (viewportHeightPx <= 0 || viewportWidthPx <= 0) return@LaunchedEffect
        val paragraphs = document.paragraphs
        val anchor = (anchorRequestState.value ?: currentParagraphState.value).coerceIn(0, paragraphs.lastIndex.coerceAtLeast(0))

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
            layoutState.value = verticalLayout
            anchorRequestState.value = null
            withFrameNanos { }
            lazyListState.scrollToItem(anchor)
            return@LaunchedEffect
        }

        val measureWidth = (viewportWidthPx - with(density) { (marginDp * 2).dp.toPx() }).toInt().coerceAtLeast(1)
        // 页面可用高度 = 窗口 - 状态栏 - 顶栏 - 页脚带 - 系统导航条 - 2dp 余量。
        //
        // 导航条那段必须显式减掉：它属于系统区域（edge-to-edge），
        // 正文画进去就会被遮住。旧实现只减了 28dp，遇到导航条更高的机型
        // 就是「页底最后一行被切掉半行」—— 与顶部用同一个 WindowInsets 来源，
        // 才能保证排版高度和渲染时的实际留白是同一个数。
        val pageHeight =
            (
                viewportHeightPx.toFloat() -
                    with(density) { topInsetDp.toPx() } -
                    with(density) { READER_TOP_BAR_HEIGHT.toPx() } -
                    with(density) { READER_FOOTER_BAND.toPx() } -
                    with(density) { bottomInsetDp.toPx() } -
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
                    // 导航条高度也算进缓存键：换导航方式（手势/三键）后页边界必须重排
                    heightDp =
                        viewportHeightPx -
                            with(density) { topInsetDp.toPx() }.toInt() -
                            with(density) { bottomInsetDp.toPx() }.toInt(),
                    indentEm = indentEm,
                    paragraphSpacingDp = paragraphSpacingDp,
                    fontName = fontFamily.name,
                ),
            )

        // 仅在首次打开大书时先查磁盘页边界缓存
        if (layoutState.value == null && paragraphs.size > 800) {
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
                layoutState.value = cachedLayout
                anchorRequestState.value = null
                withFrameNanos { }
                pagerState.scrollToPage(paragraphToPage(cachedLayout.starts, readerDisplayIndexOf(cachedLayout, anchor)))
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
                    isActive = { coroutineContext.isActive },
                )
            }
        currentCoroutineContext().ensureActive()
        layoutState.value = phase1Layout
        anchorRequestState.value = null
        withFrameNanos { }
        pagerState.scrollToPage(paragraphToPage(phase1Layout.starts, readerDisplayIndexOf(phase1Layout, anchor)))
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
                                        // 旧排版被新设置取消时，后台分片估算也必须尽快停下。
                                        if (!currentCoroutineContext().isActive) return@async
                                        lines[i] = estimator.measure(paragraphs[i])
                                    }
                                }
                            }
                        }.awaitAll()
                }
                currentCoroutineContext().ensureActive()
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
                    isActive = { coroutineContext.isActive },
                )
            }

        currentCoroutineContext().ensureActive()
        val liveAnchor = (anchorRequestState.value ?: currentParagraphState.value).coerceIn(0, paragraphs.lastIndex.coerceAtLeast(0))
        layoutState.value = fullLayout
        anchorRequestState.value = null
        withFrameNanos { }
        pagerState.scrollToPage(paragraphToPage(fullLayout.starts, readerDisplayIndexOf(fullLayout, liveAnchor)))
        withContext(Dispatchers.IO) {
            writePageCache(
                cacheFile,
                paragraphs.size,
                fullLayout.starts,
                fullLayout.sourceOfDisplay,
                fullLayout.displayRanges,
            )
        }
        PjmLogger.i("Reader", "全书排版完成: ${file.name} 段落 ${paragraphs.size} 页 ${fullLayout.pageCount}")
    }
}
