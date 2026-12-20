package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.RequestBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 请求硬上限：无论上游装配出什么，发出去的请求都不能超过 [RequestBudget.ABSOLUTE_MAX_TOKENS]。
 *
 * 这一层专门防「逻辑 bug 把几十万 token 塞进一次请求」：
 * 摘要膨胀、检索回灌整本书、工具输出没限长、某次重构丢了边界。
 * 正常路径测不出来，所以用纯函数把边界钉死。
 */
class RequestBudgetTest {
    /** 400 个 ASCII 字符 ≈ 100 token；再加协议开销 4 */
    private fun msg(
        role: String,
        chars: Int = 400,
    ) = AiMessage(role = role, content = "a".repeat(chars))

    private fun round() = listOf(msg("user"), msg("assistant"))

    @Test
    fun underLimitKeepsHistoryUntouched() {
        val history = round() + round()
        val kept = RequestBudget.trim(prompt = "a".repeat(400), inputText = null, history = history, maxTokens = 100_000)
        assertEquals(history, kept)
    }

    /** 超限时按整轮从最旧端丢，不能留下「只有回答没有提问」的孤儿 */
    @Test
    fun overLimitDropsOldestRoundsAsWhole() {
        val history = round() + round() + round()
        // prompt 100 token，历史预算 250：两轮（2 × 208）放不下，一轮（208）放得下
        val kept = RequestBudget.trim(prompt = "a".repeat(400), inputText = null, history = history, maxTokens = 350)
        assertEquals(2, kept.size)
        assertEquals("user", kept.first().role)
        assertEquals("assistant", kept.last().role)
        assertEquals(history.takeLast(2), kept)
    }

    /** 最后一轮永远不丢：用户刚问的这句没了，这次请求就没有意义 */
    @Test
    fun neverDropsTheCurrentRound() {
        val history = round() + round()
        val kept = RequestBudget.trim(prompt = "a".repeat(400), inputText = null, history = history, maxTokens = 320)
        assertEquals(history.takeLast(2), kept)
    }

    /** 最后一轮自己就超了（超长工具输出之类）：只留最后一条用户消息，不能把 assistant 回答当成问题发出去 */
    @Test
    fun singleOversizedRoundKeepsOnlyLastUserMessage() {
        val history = listOf(msg("user", 40_000), msg("assistant", 40_000))
        val kept = RequestBudget.trim(prompt = "a".repeat(400), inputText = null, history = history, maxTokens = 1_000)
        assertEquals(1, kept.size)
        assertEquals("user", kept.single().role)
        assertEquals(history.first(), kept.single())
    }

    /** 回归：历史最后一条是工具回执（本轮收尾请求）且整轮超限时，仍要保留那条用户提问 */
    @Test
    fun oversizedRoundEndingWithToolKeepsTheUserQuestion() {
        val user = msg("user", 400)
        val tool = AiMessage(role = "tool", content = "b".repeat(40_000), toolName = "list_cabinet", toolCallId = "c1")
        val kept = RequestBudget.trim(prompt = "a".repeat(400), inputText = null, history = listOf(user, tool), maxTokens = 1_000)
        assertEquals(1, kept.size)
        assertEquals(user, kept.single())
    }

    /** 有窗口就按窗口，但没有窗口时不能拿猜的数字去裁，只能用绝对上限 */
    @Test
    fun hardLimitUsesWindowButNeverExceedsAbsolute() {
        assertEquals(8_000, RequestBudget.hardLimit(8_000))
        assertEquals(RequestBudget.ABSOLUTE_MAX_TOKENS, RequestBudget.hardLimit(null))
        assertEquals(RequestBudget.ABSOLUTE_MAX_TOKENS, RequestBudget.hardLimit(0))
        assertEquals(RequestBudget.ABSOLUTE_MAX_TOKENS, RequestBudget.hardLimit(1_000_000))
    }

    /** 空历史不能炸（新会话第一句时就是空的） */
    @Test
    fun emptyHistoryStaysEmpty() {
        assertTrue(RequestBudget.trim(prompt = "x", inputText = null, history = emptyList(), maxTokens = 1_000).isEmpty())
    }
}
