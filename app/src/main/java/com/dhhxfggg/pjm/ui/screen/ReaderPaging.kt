package com.dhhxfggg.pjm.ui.screen

import android.graphics.Typeface
import android.text.TextPaint
import com.dhhxfggg.pjm.domain.reader.BookChapter
import com.dhhxfggg.pjm.domain.reader.BookDocument
import com.dhhxfggg.pjm.domain.reader.BookFormat
import com.dhhxfggg.pjm.domain.reader.ChapterDetection
import com.dhhxfggg.pjm.domain.reader.Paginator
import java.io.File

// 分页结果与页边界缓存的读写。
//
// 页边界缓存按「排版参数组合」落盘：同一本书换字号再换回来时直接读回旧边界，
// 不必重排整本。缓存键必须覆盖所有影响断行的参数 —— 少一个就会读到
// 另一种排版的结果，表现为页数对不上、跳页落错位置。

/** 一次原子提交的排版结果，保证页边界与显示段落始终同步 */
internal data class PaginatedLayout(
    val starts: List<Int>,
    val sourceOfDisplay: IntArray,
    val displayParagraphs: List<String>,
    val displayIsHeading: BooleanArray,
    val displayRanges: List<Pair<Int, Int>>,
    val isFullBook: Boolean,
) {
    val pageCount: Int get() = starts.size.coerceAtLeast(1)

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

/**
 * 识别哪些源段落下标应当作为「章节标题」单独排版（取消首行缩进、加粗、放大字号并增加段前段后留白）。
 */
internal fun detectHeadingIndices(book: BookDocument): Set<Int> {
    if (book.chapters.isEmpty()) return emptySet()
    val set = HashSet<Int>(book.chapters.size)
    for (ch in book.chapters) {
        val idx = ch.startParagraph
        val p = book.paragraphs.getOrNull(idx) ?: continue
        val trimmed = p.trim()
        if (trimmed.isEmpty()) continue
        if (trimmed == ch.title.trim() ||
            (trimmed.length <= 60 && ChapterDetection.isChapterTitle(trimmed)) ||
            book.format == BookFormat.MARKDOWN
        ) {
            set.add(idx)
        }
    }
    return set
}

/**
 * 计算大书「首屏瞬开 / 调设置瞬时响应」的局部排版窗口。
 *
 * 整本上万段在切换字号时先排当前阅读位置附近约 300~450 段（仅需几毫秒），
 * 让用户立即看到调整后的结果、不再出现全屏转圈，再在后台完成全书重排。
 */
internal fun localWindowRange(
    paragraphsSize: Int,
    anchor: Int,
    chapters: List<BookChapter>,
): IntRange {
    if (paragraphsSize <= 0) return IntRange.EMPTY
    if (paragraphsSize <= 800) return 0 until paragraphsSize
    val safeAnchor = anchor.coerceIn(0, paragraphsSize - 1)
    var start = (safeAnchor - 120).coerceAtLeast(0)
    var end = (safeAnchor + 260).coerceAtMost(paragraphsSize)
    if (chapters.isNotEmpty()) {
        val chIdx =
            chapters.indexOfLast { it.startParagraph <= safeAnchor }.takeIf { it >= 0 } ?: 0
        val chStart = chapters[chIdx].startParagraph
        if (safeAnchor - chStart <= 180) start = minOf(start, chStart)
        val nextChStart = chapters.getOrNull(chIdx + 1)?.startParagraph ?: paragraphsSize
        if (nextChStart - safeAnchor <= 240) end = maxOf(end, nextChStart)
    }
    return start until end
}

/**
 * 将给定的源段落区间 `[range.first .. range.last]` 排版成 [PaginatedLayout]。
 *
 * 纯计算函数，应在 `Dispatchers.Default` 上调用。
 */
internal fun paginateRange(
    paragraphs: List<String>,
    range: IntRange,
    headingIndices: Set<Int>,
    measureWidth: Int,
    pageHeight: Float,
    bodyTypeface: Typeface,
    bodySizePx: Float,
    firstLineIndentPx: Int,
    oneLineHeight: Int,
    lineStepPx: Int,
    paragraphGapPx: Float,
    headingSizePx: Float,
    headingOneLineHeight: Int,
    headingLineStepPx: Int,
    headingExtraPadPx: Float,
    lineCache: ReaderLineCache,
    measureCacheKey: String,
    cachedBodyLines: IntArray?,
    isFullBook: Boolean,
    isActive: () -> Boolean = { true },
): PaginatedLayout {
    if (range.isEmpty() || paragraphs.isEmpty()) {
        return PaginatedLayout(
            starts = listOf(0),
            sourceOfDisplay = intArrayOf(),
            displayParagraphs = emptyList(),
            displayIsHeading = booleanArrayOf(),
            displayRanges = emptyList(),
            isFullBook = isFullBook,
        )
    }

    fun bodyHeightOf(lines: Int): Float = (oneLineHeight + (lines - 1).coerceAtLeast(0) * lineStepPx).toFloat() + paragraphGapPx

    fun headingHeightOf(lines: Int): Float = (headingOneLineHeight + (lines - 1).coerceAtLeast(0) * headingLineStepPx).toFloat() + headingExtraPadPx

    val bodyPaint =
        TextPaint().apply {
            typeface = bodyTypeface
            textSize = bodySizePx
            isAntiAlias = true
        }
    val headingPaint =
        TextPaint().apply {
            typeface = Typeface.create(bodyTypeface, Typeface.BOLD)
            textSize = headingSizePx
            isAntiAlias = true
        }
    val bodyEstimator = ReaderLineEstimator(bodyPaint, measureWidth, lineCache, measureCacheKey, firstLineIndentPx)
    val headingEstimator = ReaderLineEstimator(headingPaint, measureWidth, ReaderLineCache(), measureCacheKey + "_h", 0)
    val maxLinesPerPage = ((pageHeight - oneLineHeight) / lineStepPx).toInt().coerceAtLeast(1)

    val count = range.last - range.first + 1
    val builtDisplay = ArrayList<String>(count)
    val builtSources = ArrayList<Int>(count)
    val builtHeadings = ArrayList<Boolean>(count)
    val builtRanges = ArrayList<Pair<Int, Int>>(count)
    val displayHeights = ArrayList<Float>(count)

    for (index in range) {
        // 协程取消是协作式的：连续拖字号/行距会重启分页，旧任务必须尽快让出 CPU，
        // 否则会在后台与新一轮排版并发抢核。每 16 段检查一次，开销可忽略。
        if (((index - range.first) and 15) == 0 && !isActive()) break
        val text = paragraphs[index]
        val isHeading = index in headingIndices
        if (isHeading) {
            val hLines = headingEstimator.measure(text).coerceAtLeast(1)
            builtDisplay.add(text)
            builtSources.add(index)
            builtHeadings.add(true)
            builtRanges.add(0 to text.length)
            displayHeights.add(headingHeightOf(hLines))
            continue
        }
        val linesHere =
            when {
                text.isEmpty() -> 0
                cachedBodyLines != null && index in cachedBodyLines.indices -> cachedBodyLines[index]
                else -> bodyEstimator.measure(text)
            }
        if (linesHere > maxLinesPerPage) {
            val chunks = bodyEstimator.splitToFitWithLines(text, maxLinesPerPage)
            var cursorChar = 0
            chunks.forEach { chunk ->
                val startChar = text.indexOf(chunk.text, cursorChar).let { if (it >= 0) it else cursorChar }
                val endChar = (startChar + chunk.text.length).coerceAtMost(text.length)
                builtDisplay.add(chunk.text)
                builtSources.add(index)
                builtHeadings.add(false)
                builtRanges.add(startChar to endChar)
                displayHeights.add(bodyHeightOf(chunk.lineCount))
                cursorChar = endChar
            }
        } else {
            builtDisplay.add(text)
            builtSources.add(index)
            builtHeadings.add(false)
            builtRanges.add(0 to text.length)
            displayHeights.add(if (text.isEmpty()) paragraphGapPx * 1.5f else bodyHeightOf(linesHere))
        }
    }

    val starts = Paginator.paginate(displayHeights.toFloatArray(), pageHeight)
    return PaginatedLayout(
        starts = starts,
        sourceOfDisplay = builtSources.toIntArray(),
        displayParagraphs = builtDisplay,
        displayIsHeading = builtHeadings.toBooleanArray(),
        displayRanges = builtRanges,
        isFullBook = isFullBook,
    )
}

/**
 * 取出第 [pageIndex] 页的段落索引区间 `[from, to)`。
 */
internal fun pageBounds(
    displayCount: Int,
    starts: List<Int>,
    pageIndex: Int,
): IntRange {
    if (starts.isEmpty() || displayCount <= 0) return IntRange.EMPTY
    val from = (starts.getOrNull(pageIndex) ?: return IntRange.EMPTY).coerceIn(0, displayCount)
    val to = (starts.getOrNull(pageIndex + 1) ?: displayCount).coerceIn(from, displayCount)
    return from until to
}

/**
 * 这个显示段是不是「被切开的续排段」。
 *
 * 比一页还高的段落必须切开（左右翻页没有页内滚动），切出来的第 2 段起是**同一段话的后半截**。
 * 判断依据是它在源段落里的起始字符位置：只有段落的第一段从 0 开始，其余都从中间开始。
 *
 * 为什么非要区分：首行缩进只属于段落的**第一行**。续排段如果也缩进，它会比排版时算的高度
 * 多折一行 —— 页面底部溢出、最后一行被切掉一半（真机上就是这样）。
 * 缩进一去掉，续排段单独重排出的行数与切分时记录的完全一致，页面刚好装下。
 *
 * @param range 该显示段在源段落里的字符区间；null（竖排滚动模式）永远不是续排段
 */
internal fun isContinuationChunk(range: Pair<Int, Int>?): Boolean = range != null && range.first > 0

/**
 * 取出第 [pageIndex] 页的段落视图。
 */
internal fun pageSlice(
    paragraphs: List<String>,
    starts: List<Int>,
    pageIndex: Int,
): List<String> {
    val bounds = pageBounds(paragraphs.size, starts, pageIndex)
    if (bounds.isEmpty()) return emptyList()
    return paragraphs.subList(bounds.first, bounds.last + 1)
}

/**
 * 段落下标 → 页下标，用于章节跳转。对页起始点做二分，复杂度 O(log n)。
 */
internal fun paragraphToPage(
    starts: List<Int>,
    paragraphIndex: Int,
): Int = Paginator.pageOf(starts, paragraphIndex)

/**
 * 在单调递增的「显示页 → 源段落」映射里找第一个 >= target 的下标。
 *
 * 源段落在整本书里是单调的，所以可以二分；找不到返回 -1。
 */
internal fun firstSourceAtLeast(
    sourceOfDisplay: IntArray,
    target: Int,
): Int {
    var low = 0
    var high = sourceOfDisplay.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (sourceOfDisplay[mid] < target) low = mid + 1 else high = mid
    }
    return if (low < sourceOfDisplay.size) low else -1
}

internal fun percentOf(
    page: Int,
    total: Int,
): Int = if (total <= 0) 0 else ((page + 1) * 100 / total).coerceIn(0, 100)

/**
 * 书籍的稳定键：路径 → SHA-256 前 8 字节十六进制。
 */
internal fun readerFileKey(path: String): String {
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

internal fun readerCacheKey(
    file: File,
    fontSize: Float,
    lineSpacing: Float,
    marginDp: Int,
    widthDp: Int,
    heightDp: Int,
    indentEm: Int = 0,
    paragraphSpacingDp: Int = 6,
    fontName: String = "Serif",
): String =
    listOf(
        // v12：切分规则从「按行边界切」改成「按句末切」，旧缓存的页边界不能再用
        "v12",
        readerFileKey(file.absolutePath),
        file.length(),
        file.lastModified(),
        fontSize,
        lineSpacing,
        marginDp,
        widthDp,
        heightDp,
        indentEm,
        paragraphSpacingDp,
        fontName,
    ).joinToString("-")

internal fun readerCacheFile(
    context: android.content.Context,
    key: String,
): File {
    val dir = File(context.cacheDir, "reader_pages").apply { mkdirs() }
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
    return File(dir, "v12-" + sb.toString() + ".pag")
}

/** 只保留当前排版版本的 .pag 缓存，其余版本的文件不会被读取，启动时清掉以免占空间。 */
internal fun cleanStalePageCaches(context: android.content.Context) {
    val dir = File(context.cacheDir, "reader_pages")
    if (!dir.isDirectory) return
    dir.listFiles()?.forEach { file ->
        if (!file.name.startsWith("v12-")) runCatching { file.delete() }
    }
}

/**
 * 页缓存。格式（v12）：
 *  第一行：源段落数
 *  第二行：每个显示段的切分信息，逗号分隔的 `源段落下标:起始字符:结束字符`
 *  第三行：每页起始显示段下标（逗号分隔）
 */
internal data class PageCache(
    val starts: List<Int>,
    /** 每个显示段对应的源段落下标 */
    val sourceOfDisplay: IntArray,
    /** 每个显示段在源段落里的字符区间 [start, end) */
    val displayRanges: List<Pair<Int, Int>>,
)

internal fun readPageCache(
    file: File,
    paragraphCount: Int,
): PageCache? {
    if (!file.exists()) return null
    return runCatching {
        val lines = file.readLines()
        if (lines.size < 3) return null
        if (lines[0].toIntOrNull() != paragraphCount) return null
        val triples =
            lines[1]
                .split(',')
                .mapNotNull { part ->
                    val p = part.split(':')
                    if (p.size != 3) null else Triple(p[0].toIntOrNull(), p[1].toIntOrNull(), p[2].toIntOrNull())
                }.mapNotNull { (a, b, c) ->
                    if (a != null && b != null && c != null) Triple(a, b, c) else null
                }
        val starts = lines[2].split(',').mapNotNull { it.toIntOrNull() }
        if (triples.isEmpty() || starts.isEmpty()) return null
        PageCache(starts, triples.map { it.first }.toIntArray(), triples.map { it.second to it.third })
    }.getOrNull()
}

internal fun writePageCache(
    file: File,
    paragraphCount: Int,
    starts: List<Int>,
    sourceOfDisplay: IntArray,
    displayRanges: List<Pair<Int, Int>>,
) {
    runCatching {
        val dir = file.parentFile ?: return@runCatching
        dir.listFiles()?.let { files ->
            if (files.size > 40) files.sortedBy { it.lastModified() }.take(files.size - 40).forEach { it.delete() }
        }
        val segments =
            sourceOfDisplay.indices.joinToString(",") { i ->
                val (start, end) = displayRanges.getOrNull(i) ?: (0 to 0)
                "${sourceOfDisplay[i]}:$start:$end"
            }
        file.writeText(
            paragraphCount.toString() + "\n" + segments + "\n" + starts.joinToString(",") + "\n",
        )
    }
}
