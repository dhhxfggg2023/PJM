package com.dhhxfggg.pjm

import android.graphics.Typeface
import android.text.TextPaint
import com.dhhxfggg.pjm.ui.screen.ReaderLineCache
import com.dhhxfggg.pjm.ui.screen.ReaderLineEstimator
import com.dhhxfggg.pjm.ui.screen.isContinuationChunk
import com.dhhxfggg.pjm.ui.screen.sentenceCutOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 超长段落跨页时的切分规则。
 *
 * ### 为什么要有这组断言
 * 真机截图里出现过这种页尾：「他后来试着把这些写下来，可每次写到一半就停」——
 * 一句话被页边界劈成两半，下半句翻到下一页。原因是超长段落只按**行边界**切，
 * 切点落在句子中间。
 *
 * 修法是把切点挪到句末标点之后。这里钉住三件事：
 *  1. 句末切点找得对（含「」这类收尾符号要跟着上一页）；
 *  2. 切成几片之后拼回去与原文一字不差（切分不能丢字或重字）；
 *  3. 每片的行数就是它自己排版后的行数（页面高度按这个数字算，错了就会溢出页面）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderSentenceSplitTest {
    private fun estimator(indentPx: Int = 0): ReaderLineEstimator =
        ReaderLineEstimator(
            paint =
                TextPaint().apply {
                    typeface = Typeface.SERIF
                    textSize = 32f
                    isAntiAlias = true
                },
            widthPx = 320,
            cache = ReaderLineCache(),
            cacheKey = "sentence-split",
            firstLineIndentPx = indentPx,
        )

    @Test
    fun sentenceCutTakesTheLastFullStopBeforeTheLimit() {
        val text = "第一句。第二句。"
        assertEquals("整段都算得下时，切点就是末尾", 8, sentenceCutOffset(text, 0, text.length))
        assertEquals("只看 limit 之前的部分", 4, sentenceCutOffset(text, 0, 4))
        assertEquals("limit 落在句中小半截时退回上一句末", 4, sentenceCutOffset(text, 0, 6))
    }

    @Test
    fun sentenceCutKeepsClosingQuotesWithTheSentence() {
        val text = "他说：「走吧。」后来"
        // limit 卡在 。之后、」之前：收尾符号不能留到下一页当行首
        assertEquals(7, sentenceCutOffset(text, 0, 7))
        // limit 允许带上 」，切点就越过它
        assertEquals(8, sentenceCutOffset(text, 0, 8))
    }

    @Test
    fun sentenceCutReturnsMinusOneWithoutPunctuation() {
        assertEquals("没有句末标点就没有句末切点", -1, sentenceCutOffset("甲乙丙丁", 0, 4))
        assertEquals("区间为空也不该崩", -1, sentenceCutOffset("甲乙", 0, 0))
        assertEquals("from 之后的标点才算", -1, sentenceCutOffset("甲。乙", 2, 3))
    }

    @Test
    fun longParagraphIsCutAtSentenceEndNotAtLineEnd() {
        // 3 行 > maxLines=2；第 2 行行尾是「戊」，句末在它前面 —— 正是要覆盖的情形
        val text = "甲。\n乙丙丁。戊\n己"
        val chunks = estimator().splitToFitWithLines(text, maxLines = 2)
        assertTrue("应当被切开", chunks.size >= 2)
        assertEquals("第一片应停在句末，而不是行尾的「戊」", "甲。\n乙丙丁。", chunks[0].text)
        assertEquals("第一片自己排版占 2 行", 2, chunks[0].lineCount)
        assertEquals("切分后拼回去必须与原文一字不差", text, chunks.joinToString("") { it.text })
    }

    @Test
    fun longParagraphWithoutPunctuationStillGetsCut() {
        val text = "甲乙丙\n丁戊己\n庚辛壬"
        val chunks = estimator().splitToFitWithLines(text, maxLines = 2)
        assertTrue("没有句末标点也必须切开，否则这一页永远翻不到", chunks.size >= 2)
        assertEquals("拼回去必须与原文一致", text, chunks.joinToString("") { it.text })
        assertTrue("每片都不该超过页行数", chunks.all { it.lineCount <= 2 })
    }

    @Test
    fun continuationChunkIsDetectedFromItsRange() {
        assertFalse("段落第一片带首行缩进", isContinuationChunk(0 to 40))
        assertTrue("从中间开始的才是续排段", isContinuationChunk(40 to 80))
        assertFalse("竖排滚动没有切分，也就没有续排段", isContinuationChunk(null))
    }
}
