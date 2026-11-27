package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.ThumbnailSyncPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 缩略图同步策略测试（直接调用真实实现，不复制逻辑）。
 *
 * 回归目标有两处，都是实际踩过的：
 * 1. 解码不出缩略图的视频（0 字节 / 编码不支持 / 分片流）永远生成不出来，
 *    旧实现 1.5 秒一轮无退避地无限重试，进程存活期间持续耗电发热。
 * 2. 修退避时差点漏掉更关键的一半：**失败计数必须参与批次选取**。
 *    视频顺序固定（lastModified 倒序），坏文件一直在队头；若只把上限用在
 *    「是否还有剩余」的判定上，40 个坏文件会永久占满每一批，
 *    后面的好视频一个都进不来，而循环因仍「有剩余」永不收敛。
 */
class ThumbnailBackoffTest {
    @Test
    fun firstIdleRoundKeepsBaseDelay() {
        assertEquals("首轮空转保持 1.5 秒，不必立刻惩罚", 1500L, ThumbnailSyncPolicy.backoffMs(1))
    }

    @Test
    fun consecutiveIdleRoundsGrowExponentially() {
        assertEquals(3000L, ThumbnailSyncPolicy.backoffMs(2))
        assertEquals(6000L, ThumbnailSyncPolicy.backoffMs(3))
        assertEquals(12_000L, ThumbnailSyncPolicy.backoffMs(4))
    }

    @Test
    fun backoffIsCappedSoSyncNeverStallsForever() {
        assertEquals("退避必须封顶在 30 秒，否则新视频的缩略图永远不生成", 30_000L, ThumbnailSyncPolicy.backoffMs(50))
        assertTrue(ThumbnailSyncPolicy.backoffMs(1000) <= 30_000L)
    }

    @Test
    fun backoffIsMonotonicWhileGrowing() {
        var prev = 0L
        for (r in 1..8) {
            val v = ThumbnailSyncPolicy.backoffMs(r)
            assertTrue("退避应单调不减（rounds=" + r + ", " + prev + " -> " + v + "）", v >= prev)
            prev = v
        }
    }

    // ---- 核心回归：坏文件必须被排除出批次 ----

    @Test
    fun healthyVideoIsAlwaysEligible() {
        assertTrue(ThumbnailSyncPolicy.isEligible("videos/a.mp4", emptyMap()))
        assertTrue(ThumbnailSyncPolicy.isEligible("videos/a.mp4", mapOf("videos/a.mp4" to 2)))
    }

    @Test
    fun videoAtAttemptLimitIsNoLongerEligible() {
        assertFalse(
            "达到失败上限的视频必须被排除出批次，否则它会永久占住队头、饿死后面的好视频",
            ThumbnailSyncPolicy.isEligible(
                "videos/broken.mp4",
                mapOf("videos/broken.mp4" to ThumbnailSyncPolicy.MAX_DECODE_ATTEMPTS),
            ),
        )
    }

    @Test
    fun exclusionIsPerVideoNotGlobal() {
        // 一个坏文件达到上限，不能连带影响其它视频
        val attempts = mapOf("videos/broken.mp4" to ThumbnailSyncPolicy.MAX_DECODE_ATTEMPTS)
        assertFalse(ThumbnailSyncPolicy.isEligible("videos/broken.mp4", attempts))
        assertTrue(ThumbnailSyncPolicy.isEligible("videos/fine.mp4", attempts))
    }

    // ---- 核心回归：坏文件不得饿死好视频 ----

    @Test
    fun brokenFilesAtHeadDoNotStarveHealthyVideos() {
        // 真实形态：40 个永久失败的文件排在最前面，好视频排在后面。
        val broken = (1..40).map { "videos/broken" + it + ".mp4" }
        val healthy = (1..5).map { "videos/good" + it + ".mp4" }
        val ordered = broken + healthy
        val attempts = broken.associateWith { ThumbnailSyncPolicy.MAX_DECODE_ATTEMPTS }

        val batch = ThumbnailSyncPolicy.selectBatch(ordered, attempts, batchSize = 40)

        assertEquals("坏文件被剔除后，批次里必须全是好视频", healthy, batch)
        assertTrue(
            "只要还有好视频，就必须报告「仍有剩余」，否则循环会提前收敛",
            ThumbnailSyncPolicy.hasRemaining(ordered, attempts),
        )
    }

    @Test
    fun allBrokenMeansNothingLeftToDo() {
        val ordered = (1..10).map { "videos/broken" + it + ".mp4" }
        val attempts = ordered.associateWith { ThumbnailSyncPolicy.MAX_DECODE_ATTEMPTS }
        assertTrue("全部达到失败上限时批次为空", ThumbnailSyncPolicy.selectBatch(ordered, attempts, 40).isEmpty())
        assertFalse(
            "没有可重试项时必须报告收敛，不再是「还有剩余」——否则退避会无限空转",
            ThumbnailSyncPolicy.hasRemaining(ordered, attempts),
        )
    }

    @Test
    fun batchSizeStillCapsWork() {
        val ordered = (1..100).map { "videos/v" + it + ".mp4" }
        val batch = ThumbnailSyncPolicy.selectBatch(ordered, emptyMap(), batchSize = 40)
        assertEquals("单轮工作量仍受 BATCH_SIZE 约束", 40, batch.size)
        assertEquals("应按原有顺序取前 40 个", "videos/v1.mp4", batch.first())
    }
}
