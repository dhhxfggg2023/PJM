package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.TakeoverBackgroundVerdict
import org.junit.Assert.assertEquals
import org.junit.Test

/** 接管后台状态 verdict 分支回归：健康 / 停摆 / 从未扫描，以及断档计数透传。 */
class TakeoverBackgroundVerdictTest {
    @Test
    fun verdictDistinguishesOkBadAndNone() {
        val now = 10_000_000L
        val none = TakeoverBackgroundVerdict.evaluate(lastScanAt = 0L, gapCount = 0, now = now)
        assertEquals(TakeoverBackgroundVerdict.Kind.NONE, none.kind)
        val ok = TakeoverBackgroundVerdict.evaluate(lastScanAt = now - 2 * 60_000L, gapCount = 0, now = now)
        assertEquals(TakeoverBackgroundVerdict.Kind.OK, ok.kind)
        assertEquals(2, ok.ageMin)
        val bad = TakeoverBackgroundVerdict.evaluate(lastScanAt = now - 8 * 60_000L, gapCount = 2, now = now)
        assertEquals(TakeoverBackgroundVerdict.Kind.BAD, bad.kind)
        assertEquals(8, bad.ageMin)
        assertEquals(2, bad.gapCount)
    }
}
