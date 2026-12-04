package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.LrcParser
import com.dhhxfggg.pjm.domain.util.LyricsLocator
import com.dhhxfggg.pjm.domain.util.SleepTimerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3 新增的纯函数测试。
 *
 * 覆盖三处「界面看不出来、但功能整条不可达」的接线：
 * - 歌词查找：库内文件带 UUID 尾缀，按物理名找不到同名 .lrc（#196）
 * - LRC 解析：多时间标签、无标签行
 * - 睡眠定时器状态：分钟制与按首数制严格互斥（#197）
 */
class F3ReachabilityTest {
    // ---------------- #196 歌词查找 ----------------

    @Test
    fun lyricsMatchAcrossDifferentUuidSuffixes() {
        // 同一首歌的音频与歌词入库时拿到不同的 UUID，但原名相同
        val hit =
            LyricsLocator.matchLyricsName(
                audioDiskName = "夜空中最亮的星_0123456789abcdef.mp3",
                candidateNames = listOf("夜空中最亮的星_0123456789abcdef.lrc"),
            )
        assertNotNull("UUID 尾缀不同的同名 .lrc 必须能配上", hit)
        assertEquals("夜空中最亮的星_0123456789abcdef.lrc", hit)
    }

    @Test
    fun lyricsMatchAcrossDifferentUuidsOnBothSides() {
        val hit =
            LyricsLocator.matchLyricsName(
                audioDiskName = "Song_a_1111111111111111.mp3",
                candidateNames = listOf("Song_a_2222222222222222.lrc", "Other_3333333333333333.lrc"),
            )
        assertEquals("Song_a_2222222222222222.lrc", hit)
    }

    @Test
    fun lyricsDoNotMatchDifferentSongNames() {
        val hit =
            LyricsLocator.matchLyricsName(
                audioDiskName = "A_1111111111111111.mp3",
                candidateNames = listOf("B_2222222222222222.lrc"),
            )
        assertNull("不同歌名不能配上", hit)
    }

    @Test
    fun lyricsMatchIgnoresNonLrcFiles() {
        val hit =
            LyricsLocator.matchLyricsName(
                audioDiskName = "A_1111111111111111.mp3",
                candidateNames = listOf("A_2222222222222222.txt", "A_3333333333333333.mp3"),
            )
        assertNull("只有 .lrc 才算歌词", hit)
    }

    @Test
    fun lyricsMatchWorksWithoutUuidSuffix() {
        // 名字本身没有 UUID 尾缀（老数据）时也要能配上
        val hit =
            LyricsLocator.matchLyricsName(
                audioDiskName = "plain.mp3",
                candidateNames = listOf("plain.lrc"),
            )
        assertEquals("plain.lrc", hit)
    }

    // ---------------- LRC 解析 ----------------

    @Test
    fun lrcParsesMinuteSecondCentisecond() {
        val parsed = LrcParser.parse("[00:12.34]hello")
        assertEquals(1, parsed.size)
        assertEquals(12_340L, parsed[0].first)
        assertEquals("hello", parsed[0].second)
    }

    @Test
    fun lrcParsesMinuteSecondColonCentisecond() {
        val parsed = LrcParser.parse("[00:12:34]hello")
        assertEquals(1, parsed.size)
        assertEquals(12_340L, parsed[0].first)
    }

    @Test
    fun lrcExpandsMultipleTimestampsOnOneLine() {
        val parsed = LrcParser.parse("[00:01.00][00:05.00]repeat")
        assertEquals(2, parsed.size)
        assertEquals(1_000L, parsed[0].first)
        assertEquals(5_000L, parsed[1].first)
        assertEquals("repeat", parsed[0].second)
    }

    @Test
    fun lrcSkipsLinesWithoutTimestamp() {
        val parsed = LrcParser.parse("[ti:title]" + "\n" + "[00:01.00]real line" + "\n" + "plain text")
        assertEquals(1, parsed.size)
        assertEquals("real line", parsed[0].second)
    }

    @Test
    fun lrcSortsByTime() {
        val parsed = LrcParser.parse("[00:05.00]second" + "\n" + "[00:01.00]first")
        assertEquals("first", parsed[0].second)
        assertEquals("second", parsed[1].second)
    }

    // ---------------- #197 睡眠定时器 ----------------

    @Test
    fun sleepTimerMinutesAndSongsAreMutuallyExclusive() {
        SleepTimerController.clear()
        SleepTimerController.setMinutes(30)
        assertEquals(30, SleepTimerController.state.value.minutes)
        assertEquals(0, SleepTimerController.state.value.songs)

        SleepTimerController.setSongs(5)
        assertEquals("设置按首数制必须清掉分钟制", 0, SleepTimerController.state.value.minutes)
        assertEquals(5, SleepTimerController.state.value.songs)

        SleepTimerController.setMinutes(15)
        assertEquals("设置分钟制必须清掉按首数制", 0, SleepTimerController.state.value.songs)
        assertEquals(15, SleepTimerController.state.value.minutes)
    }

    @Test
    fun sleepTimerClearResetsEverything() {
        SleepTimerController.setMinutes(30)
        SleepTimerController.clear()
        val state = SleepTimerController.state.value
        assertEquals(0, state.minutes)
        assertEquals(0, state.songs)
        assertEquals(0L, state.leftMs)
    }

    @Test
    fun sleepTimerZeroMeansOff() {
        SleepTimerController.setMinutes(30)
        SleepTimerController.setMinutes(0)
        assertEquals(0, SleepTimerController.state.value.minutes)
        assertEquals(0L, SleepTimerController.state.value.leftMs)
    }

    @Test
    fun sleepTimerLeftMsUpdateKeepsSongCountMode() {
        // 按首数制没有「剩余时间」可言：刷新 leftMs 不能把它清掉
        SleepTimerController.clear()
        SleepTimerController.setSongs(3)
        SleepTimerController.updateLeftMs(5_000L)
        val state = SleepTimerController.state.value
        assertEquals(3, state.songs)
        assertEquals(0, state.minutes)
    }

    @Test
    fun sleepTimerMinutesModeKeepsDeadline() {
        SleepTimerController.clear()
        SleepTimerController.setMinutes(10)
        val deadline = SleepTimerController.state.value.deadlineAtMs
        assertTrue("分钟制必须带到期时刻", deadline > 0L)
        SleepTimerController.updateLeftMs(9_000L)
        assertEquals("刷新剩余时间不能改到期时刻", deadline, SleepTimerController.state.value.deadlineAtMs)
    }
}
