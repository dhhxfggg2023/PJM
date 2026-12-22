package com.dhhxfggg.pjm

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
