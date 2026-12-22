package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.audio.AudioStepSpec
import org.junit.Assert.assertEquals
import org.junit.Test

/** 音频步进规格：每格步长、夹取边界与浮点尾巴清理。 */
class AudioStepSpecTest {
    @Test
    fun bandGainStepsOneDbAndClampsAtTwelve() {
        assertEquals(1.0, AudioStepSpec.bandGainDb(0.0, 1), 0.0)
        assertEquals(-1.0, AudioStepSpec.bandGainDb(0.0, -1), 0.0)
        assertEquals(12.0, AudioStepSpec.bandGainDb(12.0, 1), 0.0)
        assertEquals(-12.0, AudioStepSpec.bandGainDb(-12.0, -1), 0.0)
        // 非网格旧值（旧版滑条或导入包可能带小数）先对齐网格再走一格
        assertEquals(4.0, AudioStepSpec.bandGainDb(3.4, 1), 0.0)
        assertEquals(2.0, AudioStepSpec.bandGainDb(3.4, -1), 0.0)
    }

    @Test
    fun preampStepsOneDbWithinTwelve() {
        assertEquals(1.0, AudioStepSpec.preampDb(0.0, 1), 0.0)
        assertEquals(12.0, AudioStepSpec.preampDb(12.0, 1), 0.0)
        assertEquals(-12.0, AudioStepSpec.preampDb(-12.0, -1), 0.0)
    }

    @Test
    fun bassGainAndFrequencyUseTheirOwnBounds() {
        assertEquals(1.0, AudioStepSpec.bassGainDb(0.0, 1), 0.0)
        assertEquals(0.0, AudioStepSpec.bassGainDb(0.0, -1), 0.0)
        assertEquals(12.0, AudioStepSpec.bassGainDb(12.0, 1), 0.0)
        assertEquals(105.0, AudioStepSpec.bassFreqHz(100.0, 1), 0.0)
        assertEquals(110.0, AudioStepSpec.bassFreqHz(105.0, 1), 0.0)
        assertEquals(60.0, AudioStepSpec.bassFreqHz(60.0, -1), 0.0)
        assertEquals(200.0, AudioStepSpec.bassFreqHz(200.0, 1), 0.0)
    }

    @Test
    fun limiterAndBalanceStepsStayOnCleanDecimals() {
        assertEquals(-2.0, AudioStepSpec.limiterThresholdDb(-1.0, -1), 0.0)
        assertEquals(-24.0, AudioStepSpec.limiterThresholdDb(-24.0, -1), 0.0)
        assertEquals(0.0, AudioStepSpec.limiterThresholdDb(0.0, 1), 0.0)
        assertEquals(110.0, AudioStepSpec.limiterReleaseMs(100.0, 1), 0.0)
        assertEquals(20.0, AudioStepSpec.limiterReleaseMs(20.0, -1), 0.0)
        assertEquals(500.0, AudioStepSpec.limiterReleaseMs(500.0, 1), 0.0)
        assertEquals(0.1, AudioStepSpec.balance(0.05, 1), 0.0)
        assertEquals(-0.1, AudioStepSpec.balance(-0.05, -1), 0.0)
        assertEquals(1.0, AudioStepSpec.balance(1.0, 1), 0.0)
        assertEquals(-1.0, AudioStepSpec.balance(-1.0, -1), 0.0)
        // 0.05 + 0.05 在浮点里是 0.10000000000000002，结果必须干净
        assertEquals(0.1, AudioStepSpec.balance(AudioStepSpec.balance(0.0, 1), 1), 0.0)
    }

    @Test
    fun volumeStepsFivePercentWithinZeroAndOne() {
        assertEquals(1.0f, AudioStepSpec.volume(1.0f, 1), 0f)
        assertEquals(0.95f, AudioStepSpec.volume(1.0f, -1), 0f)
        assertEquals(0f, AudioStepSpec.volume(0f, -1), 0f)
        assertEquals(0.05f, AudioStepSpec.volume(0f, 1), 0f)
    }

    @Test
    fun nonFiniteAndZeroDirectionAreSafe() {
        assertEquals(0.0, AudioStepSpec.bandGainDb(Double.NaN, 1), 0.0)
        assertEquals(0.0, AudioStepSpec.bandGainDb(Double.POSITIVE_INFINITY, -1), 0.0)
        assertEquals(3.0, AudioStepSpec.bandGainDb(3.0, 0), 0.0)
        assertEquals(12.0, AudioStepSpec.bandGainDb(99.0, 0), 0.0)
    }
}
