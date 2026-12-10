package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.PlaybackPositionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 播放位置存储的行为测试。
 *
 * 钉的是三条用户能直接感知的规则：
 *  1. 记过的位置能读回来；
 *  2. 刚开始播（几秒内）不记 —— 否则下次打开就从「刚开始」跳起，反而别扭；
 *  3. **看完的文件不续播** —— 否则下次打开直接跳到结尾，用户看到一片黑。
 *
 * 第 3 条最容易漏：播放器播完时 currentPosition 常常比 duration 少几十毫秒，
 * 严格比较「等于总长」根本匹配不上，所以实现按「落在最后 3%」判定。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackPositionStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun reset() {
        val prefs = context.getSharedPreferences("pjm_playback_positions", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test
    fun savedPositionIsReadBack() {
        PlaybackPositionStore.save(context, "videos/a.mp4", positionMs = 90_000L, durationMs = 600_000L)
        assertEquals(90_000L, PlaybackPositionStore.positionOf(context, "videos/a.mp4"))
    }

    @Test
    fun differentFilesDoNotSharePosition() {
        PlaybackPositionStore.save(context, "videos/a.mp4", positionMs = 90_000L, durationMs = 600_000L)
        assertNull(PlaybackPositionStore.positionOf(context, "videos/b.mp4"))
    }

    @Test
    fun positionNearTheBeginningIsNotSaved() {
        // 刚开始播：没有续播价值，记下来只会让下次打开莫名跳一下
        PlaybackPositionStore.save(context, "videos/a.mp4", positionMs = 1_000L, durationMs = 600_000L)
        assertNull(PlaybackPositionStore.positionOf(context, "videos/a.mp4"))
    }

    @Test
    fun positionNearTheEndIsNotResumed() {
        // 已看完：位置落在最后 3% 内。下次打开若从这儿续播，用户看到的是一片黑
        val duration = 600_000L
        PlaybackPositionStore.save(context, "videos/a.mp4", positionMs = (duration * 0.98).toLong(), durationMs = duration)
        assertNull(PlaybackPositionStore.positionOf(context, "videos/a.mp4"))
    }

    @Test
    fun positionBeforeTheTailIsResumed() {
        // 刚好在 90%：还没看完，应该续播
        val duration = 600_000L
        PlaybackPositionStore.save(context, "videos/a.mp4", positionMs = (duration * 0.90).toLong(), durationMs = duration)
        assertEquals((duration * 0.90).toLong(), PlaybackPositionStore.positionOf(context, "videos/a.mp4"))
    }

    @Test
    fun unknownDurationStillResumes() {
        // 时长未知（还没准备好就退出）：只要位置够远就该续播
        PlaybackPositionStore.save(context, "videos/a.mp4", positionMs = 120_000L, durationMs = 0L)
        assertEquals(120_000L, PlaybackPositionStore.positionOf(context, "videos/a.mp4"))
    }

    @Test
    fun clearRemovesPosition() {
        PlaybackPositionStore.save(context, "videos/a.mp4", positionMs = 90_000L, durationMs = 600_000L)
        PlaybackPositionStore.clear(context, "videos/a.mp4")
        assertNull(PlaybackPositionStore.positionOf(context, "videos/a.mp4"))
    }

    @Test
    fun missingPositionReturnsNull() {
        assertNull(PlaybackPositionStore.positionOf(context, "videos/never-played.mp4"))
    }
}
