package com.dhhxfggg.pjm

import android.app.Application
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.dhhxfggg.pjm.ui.screen.ReaderLineCache
import com.dhhxfggg.pjm.ui.screen.ReaderLineEstimator
import com.dhhxfggg.pjm.ui.screen.paginateRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 估算器与渲染器的一致性（#263）。
 *
 * 207 号指出：估算器（TextPaint / StaticLayout）与渲染器（Compose Text）是**两套引擎**，
 * 两者的一致性没有任何测试。分页缓存一旦把偏差固化，就会长期存在 ——
 * 页数对不上、翻页跳段、底部空一截。
 *
 * 这里钉住两条：
 *  1. 估算器给出的行数与 `StaticLayout` 的真实行数一致（等宽 CJK 段落）；
 *  2. 估算器与 `StaticLayout` 用**同一套排版参数**（同一 TextPaint、同一宽度、
 *     同样的 includeFontPadding=false 与 SIMPLE 断行）—— 参数不同就没有可比性。
 */
@RunWith(RobolectricTestRunner::class)
// 用普通 Application 而不是应用真实的 MainApplication：
// 后者的 onCreate 会做磁盘 IO、拉起后台协程，在 Robolectric 里会让整个测试进程挂死。
// 这个用例只需要 StaticLayout，不需要应用组件。
@Config(sdk = [34], application = Application::class)
class F8ReaderEstimatorConsistencyTest {
    private fun paint(textSizePx: Float): TextPaint =
        TextPaint().apply {
            typeface = Typeface.SERIF
            textSize = textSizePx
            isAntiAlias = true
        }

    /** 与 ReaderScreen 的排版参数完全一致：Serif + includeFontPadding=false + SIMPLE 断行 */
    @Suppress("WrongConstant")
    private fun exactLineCount(
        text: String,
        paint: TextPaint,
        widthPx: Int,
    ): Int =
        StaticLayout
            .Builder
            .obtain(text, 0, text.length, paint, widthPx)
            .setIncludePad(false)
            .setLineSpacing(0f, 1f)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
            .lineCount

    private fun estimator(
        paint: TextPaint,
        widthPx: Int,
    ): ReaderLineEstimator =
        ReaderLineEstimator(
            paint = paint,
            widthPx = widthPx,
            cache = ReaderLineCache(),
            cacheKey = "test",
        )

    @Test
    fun uniformCjkEstimateMatchesStaticLayout() {
        val paint = paint(32f)
        val widthPx = 320
        val est = estimator(paint, widthPx)
        listOf(
            "夜色落在窗台上，他合上了书。",
            "这是一段比较长的中文正文，用来验证估算器与真实排版的一致性是否成立。",
            "短。",
        ).forEach { text ->
            assertEquals(
                "等宽 CJK 段落的估算行数必须与 StaticLayout 一致: " + text.take(10),
                exactLineCount(text, paint, widthPx),
                est.measure(text),
            )
        }
    }

    @Test
    fun estimateIsNeverZeroForNonEmptyText() {
        val paint = paint(32f)
        val est = estimator(paint, 320)
        assertTrue("非空段落的行数必须 ≥ 1", est.measure("字") >= 1)
    }

    @Test
    fun emptyTextMeasuresZeroLines() {
        val paint = paint(32f)
        val est = estimator(paint, 320)
        assertEquals("空串是 0 行（由调用方按空段规则算高度）", 0, est.measure(""))
    }

    @Test
    fun estimateIsMonotonicInTextLength() {
        val paint = paint(32f)
        val est = estimator(paint, 320)
        val short = est.measure("夜色落在窗台上。")
        val long = est.measure("夜色落在窗台上，他合上了书，又走到窗边看了看外面的天色。")
        assertTrue("更长的段落行数不得更少（$short → $long）", long >= short)
    }

    @Test
    fun cachedEstimateEqualsUncachedEstimate() {
        // 行数缓存是分页提速的关键：缓存命中后必须与首次计算完全一致，
        // 否则「翻一次页后段落高度变了」这种诡异问题会出现。
        val paint = paint(32f)
        val cache = ReaderLineCache()
        val est = ReaderLineEstimator(paint, 320, cache, "k")
        val text = "这是一段用来验证缓存一致性的中文正文，长度足以跨越多行排版。"
        val first = est.measure(text)
        val second = est.measure(text)
        assertEquals("缓存命中后行数必须一致", first, second)
    }

    @Test
    fun estimateIsIndependentOfMeasurementOrder() {
        // 缓存按「key + 长度」共享行数：先测 A 再测 B 与先测 B 再测 A，结果必须一致，
        // 否则同一本书在不同打开顺序下页数会变。
        val paint = paint(32f)
        val textA = "第一段中文正文，内容足够长以便跨越多行。"
        val textB = "第二段"
        val est1 = estimator(paint, 320)
        val a1 = est1.measure(textA)
        est1.measure(textB)
        val est2 = estimator(paint, 320)
        val b1 = est2.measure(textB)
        val a2 = est2.measure(textA)
        assertEquals("测量顺序不得影响结果", a1, a2)
        assertTrue("短段落行数不应多于长段落", b1 <= a1)
    }

    @Test
    fun splitToFitWithLinesPreservesTextAndExactLineCounts() {
        val paint = paint(32f)
        val est = estimator(paint, 320)
        // Robolectric 下 ShadowStaticLayout 仅在换行或极限宽度断行；用多行文本钉住切分与精确行数统计
        val longPara = "第一行正文内容。\n第二行正文内容。\n第三行正文内容。\n第四行正文内容。\n第五行正文内容。"
        val chunks = est.splitToFitWithLines(longPara, maxLines = 2)
        assertTrue("超长段必须被切分成多块", chunks.size == 3)
        assertEquals(listOf(2, 2, 1), chunks.map { it.lineCount })
        assertEquals("切分后拼接文本必须与原文一字不差", longPara, chunks.joinToString("") { it.text })
    }

    @Test
    fun paginateRangePlacesShortTailTogetherAfterSplit() {
        val longPara = "夜色落在窗台上，他合上了书。".repeat(60)
        val paragraphs = listOf("第一章 风起", longPara, "紧接着的短句。")
        val layout =
            paginateRange(
                paragraphs = paragraphs,
                range = 0 until paragraphs.size,
                headingIndices = setOf(0),
                measureWidth = 120,
                pageHeight = 240f,
                bodyTypeface = Typeface.SERIF,
                bodySizePx = 32f,
                firstLineIndentPx = 64,
                oneLineHeight = 36,
                lineStepPx = 54,
                paragraphGapPx = 12f,
                headingSizePx = 40f,
                headingOneLineHeight = 46,
                headingLineStepPx = 56,
                headingExtraPadPx = 30f,
                lineCache = ReaderLineCache(),
                measureCacheKey = "test_range",
                cachedBodyLines = null,
                isFullBook = true,
            )
        assertEquals("章节标题应被标记为 heading", true, layout.displayIsHeading.first())
        assertTrue("超长段切分后最后一小段应能与后面的短句同页，不该强制独占整页", layout.starts.last() < layout.displayParagraphs.size - 1)
    }

    /** 旧分页任务收到取消后必须尽快让出 CPU：只排一小段前缀就停，不能把整本书量完。 */
    @Test
    fun cancelledPaginationStopsEarlyInsteadOfFinishingWholeBook() {
        val paragraphs = List(4000) { "第${it}段足够长的中文正文，用来触发真实断行测量并让取消检查点被执行。" }
        val cache = ReaderLineCache()
        var checks = 0
        val layout =
            paginateRange(
                paragraphs = paragraphs,
                range = paragraphs.indices,
                headingIndices = emptySet(),
                measureWidth = 320,
                pageHeight = 640f,
                bodyTypeface = Typeface.SERIF,
                bodySizePx = 28f,
                firstLineIndentPx = 0,
                oneLineHeight = 32,
                lineStepPx = 48,
                paragraphGapPx = 8f,
                headingSizePx = 36f,
                headingOneLineHeight = 42,
                headingLineStepPx = 50,
                headingExtraPadPx = 20f,
                lineCache = cache,
                measureCacheKey = "cancel_check",
                cachedBodyLines = null,
                isFullBook = true,
                isActive = {
                    checks++
                    // 第一次检查放行；之后取消。
                    checks <= 1
                },
            )
        assertTrue("取消后必须提前停止，不能排完全书", layout.displayParagraphs.size < paragraphs.size)
        assertTrue("取消后仍应产出已排出的前缀而不是空布局", layout.displayParagraphs.isNotEmpty())
    }
}
