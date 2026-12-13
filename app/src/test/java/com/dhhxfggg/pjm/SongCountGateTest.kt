package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.SongCountGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「播完一首」的重复信号合并规则。
 *
 * 播放器对同一次完成会发两个信号；而两首很短（< 2 秒）的音轨连续播完
 * 是两次不同的事件。固定 2 秒去抖会把后者合并掉，这正是要修的缺陷。
 */
class SongCountGateTest {
    @Test
    fun duplicateSignalForTheSameTransitionIsMerged() {
        val gate = SongCountGate(windowMs = 250L)
        assertTrue(gate.shouldCount(fromIndex = 3, toIndex = 4, nowMs = 1_000L))
        // 同一次完成的第二个信号（毫秒级后到）
        assertFalse(gate.shouldCount(fromIndex = 3, toIndex = 4, nowMs = 1_010L))
    }

    @Test
    fun twoShortTracksAreCountedSeparately() {
        val gate = SongCountGate(windowMs = 250L)
        assertTrue("第一首", gate.shouldCount(fromIndex = 0, toIndex = 1, nowMs = 1_000L))
        // 两首各 1 秒：第二次事件的身份不同，不能被时间窗吞掉
        assertTrue("第二首", gate.shouldCount(fromIndex = 1, toIndex = 2, nowMs = 2_000L))
    }

    @Test
    fun repeatOfTheSameTrackCountsOncePerFullPlay() {
        val gate = SongCountGate(windowMs = 250L)
        assertTrue(gate.shouldCount(fromIndex = 5, toIndex = 5, nowMs = 1_000L))
        // 单曲循环的第二次完成（一整首之后）必须再算一次
        assertTrue(gate.shouldCount(fromIndex = 5, toIndex = 5, nowMs = 5_000L))
        // 但同一次完成的重复信号仍然要被合并
        assertFalse(gate.shouldCount(fromIndex = 5, toIndex = 5, nowMs = 5_010L))
    }
}
