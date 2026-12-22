package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import com.dhhxfggg.pjm.ui.screen.formatSignedDb
import com.dhhxfggg.pjm.ui.screen.formatSignedNumber
import com.dhhxfggg.pjm.ui.screen.parseBandInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 均衡器读数格式化回归：带单位的字符串与裸数字必须分开。
 *
 * 限幅阈值文案自带 `dBFS`，旧代码把带 `dB` 的读数再塞进去，界面显示成「-3 dB dBFS」。
 */
class EqualizerReadoutFormatTest {
    @Test
    fun signedNumberHasSignButNoUnit() {
        assertEquals("+3", formatSignedNumber(3.4))
        assertEquals("0", formatSignedNumber(0.0))
        assertEquals("-3", formatSignedNumber(-3.4))
        assertEquals("+12", formatSignedNumber(12.0))
        assertEquals("-24", formatSignedNumber(-24.0))
    }

    @Test
    fun signedDbCarriesSingleUnit() {
        assertEquals("-3 dB", formatSignedDb(-3.0))
        assertEquals("0 dB", formatSignedDb(0.0))
        assertEquals("+6 dB", formatSignedDb(6.0))
    }

    @Test
    fun limiterThresholdTemplateDoesNotRepeatUnit() {
        val template = "%1" + '$' + "s dBFS"
        val rendered = String.format(template, formatSignedNumber(-3.0))
        assertEquals("-3 dBFS", rendered)
        assertEquals("0 dBFS", String.format(template, formatSignedNumber(0.0)))
    }

    @Test
    fun mixerBandLabelsStaySingleLineAtEveryBand() {
        // 混音台每列只有约 1/10 屏宽，UI 缩放到 1.2 时带单位的标签会折行并压住重置按钮。
        // shortLabel 是不带空格的紧凑写法，必须覆盖全部 10 段。
        assertEquals(10, EqualizerSpec.BAND_COUNT)
        (0 until EqualizerSpec.BAND_COUNT).forEach { index ->
            val short = EqualizerSpec.shortLabel(index)
            assertEquals("第 $index 段短标签不能为空", false, short.isEmpty())
            assertEquals("第 $index 段短标签不能含空格（会折行）", false, short.any { it.isWhitespace() })
            assertEquals("第 $index 段应有完整单位标签供弹窗使用", false, EqualizerSpec.label(index).isEmpty())
        }
        assertEquals("31", EqualizerSpec.shortLabel(0))
        assertEquals("16k", EqualizerSpec.shortLabel(9))
    }

    @Test
    fun bandInputAcceptsIntegersWithinRange() {
        assertEquals(0, parseBandInput("0"))
        assertEquals(12, parseBandInput("+12"))
        assertEquals(-12, parseBandInput(" -12 "))
    }

    @Test
    fun bandInputRejectsOutOfRangeAndNonIntegers() {
        assertNull(parseBandInput("13"))
        assertNull(parseBandInput("-13"))
        assertNull(parseBandInput("1.5"))
        assertNull(parseBandInput(""))
    }
}
