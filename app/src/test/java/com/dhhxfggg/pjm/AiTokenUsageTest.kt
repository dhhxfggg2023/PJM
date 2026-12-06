package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * token 用量值对象的契约，重点是**缓存命中**。
 *
 * ### 为什么缓存这一项要单独钉
 * 缓存命中是**最省钱**的一项：命中部分通常按 1/10 甚至更低计价。
 * 一次带工具调用的排查，输入动辄上万 token，其中大部分是重复的历史 ——
 * 只看「输入 11736」用户只会觉得贵；标出「其中 9000 命中缓存」才说明
 * 钱花得比看上去少。反过来，命中率为 0 也值得看见。
 *
 * 但它是**非标准字段**，各家名字完全不同（见 RemoteAiProvider.parseUsage），
 * 而且多数网关（包括本机在用的 jetHub）根本不返回。
 * 「服务端没给」必须能区分于「命中为 0」—— 否则界面上会显示
 * 「缓存 0」，用户会以为缓存失效了，实际是根本没这个数据。
 */
class AiTokenUsageTest {
    @Test
    fun noneHasNoData() {
        assertFalse(AiTokenUsage.NONE.hasData)
        assertFalse(AiTokenUsage.NONE.hasCache)
        assertEquals(0, AiTokenUsage.NONE.totalTokens)
    }

    @Test
    fun promptOnlyCountsAsData() {
        // 模型只回了一个空正文（比如纯工具调用轮）时只有输入有意义
        assertTrue(AiTokenUsage(promptTokens = 120).hasData)
    }

    @Test
    fun completionOnlyCountsAsData() {
        assertTrue(AiTokenUsage(completionTokens = 7).hasData)
    }

    @Test
    fun totalIsPromptPlusCompletion() {
        // reasoningTokens 与 cachedTokens 都是**子集**，不能再加一遍：
        // 加了就会得出比账单大的数字。
        val usage = AiTokenUsage(promptTokens = 100, completionTokens = 20, reasoningTokens = 15, cachedTokens = 60)
        assertEquals(120, usage.totalTokens)
    }

    // ---------------------------------------------------------------------
    // 缓存命中
    // ---------------------------------------------------------------------

    @Test
    fun zeroCacheMeansNoCacheInfo() {
        // 网关不返回缓存字段时是 0 —— 界面据此**不显示**这一项。
        // 显示成「缓存 0」是错误的：用户会以为缓存失效，实际是没这个数据。
        val usage = AiTokenUsage(promptTokens = 1000, completionTokens = 50)
        assertFalse(usage.hasCache)
    }

    @Test
    fun positiveCacheIsReported() {
        val usage = AiTokenUsage(promptTokens = 1000, completionTokens = 50, cachedTokens = 800)
        assertTrue(usage.hasCache)
        assertEquals(0.8f, usage.cacheHitRate, 0.001f)
    }

    @Test
    fun cacheHitRateIsZeroWithoutPrompt() {
        // 除零保护：没有输入时命中率是 0，不是 NaN/Infinity
        assertEquals(0f, AiTokenUsage(cachedTokens = 10).cacheHitRate, 0.001f)
    }

    @Test
    fun plusAccumulatesEveryField() {
        val a = AiTokenUsage(promptTokens = 10, completionTokens = 3, reasoningTokens = 2, cachedTokens = 6)
        val b = AiTokenUsage(promptTokens = 40, completionTokens = 5, reasoningTokens = 4, cachedTokens = 30)
        val sum = a + b
        assertEquals(50, sum.promptTokens)
        assertEquals(8, sum.completionTokens)
        assertEquals(6, sum.reasoningTokens)
        // 多轮累加时缓存也要累加：这正是「命中率高说明省了很多」的证据
        assertEquals(36, sum.cachedTokens)
        assertEquals(58, sum.totalTokens)
    }

    @Test
    fun plusWithNoneIsIdentity() {
        val a = AiTokenUsage(promptTokens = 10, completionTokens = 3, cachedTokens = 4)
        assertEquals(a, a + AiTokenUsage.NONE)
    }

    @Test
    fun accumulatingManyRoundsKeepsGrowing() {
        // 模拟 5 轮工具调用：每轮输入都在变长（历史里多了上一轮的工具结果）。
        // 只取最后一轮会得到 6100 —— 比真实消耗少一半以上，这就是必须累加的原因。
        var total = AiTokenUsage.NONE
        repeat(5) { round ->
            total += AiTokenUsage(promptTokens = 1000 * (round + 1), completionTokens = 100)
        }
        assertEquals(15000, total.promptTokens)
        assertEquals(500, total.completionTokens)
        assertEquals(15500, total.totalTokens)
        assertTrue("累加必须显著大于单轮", total.totalTokens > 6100)
    }
}
