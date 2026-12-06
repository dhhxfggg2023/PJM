package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ContextManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上下文管理的契约测试。
 *
 * ### 为什么这组断言必须有
 *
 * 上下文管理是「省 token」与「不丢信息」之间的取舍，而它的失败方式很隐蔽：
 * 上下文被截断得对不对，用户**看不出来** —— 他只是觉得
 * 「AI 好像忘了我前面说过的话」。
 *
 * 最危险的一条：**孤儿工具结果**。
 * 按条数截断会把一条 tool 消息留下来，而它对应的助手 tool_calls 已经被截掉 ——
 * 那种消息会让部分 API 直接 400，整个对话从此卡死。
 * 按轮次整轮丢弃天然避免这个问题，所以这条必须被钉住。
 */
class ContextManagerTest {
    /** 一条假消息 */
    private data class Msg(
        val role: String,
        val content: String,
    )

    private fun user(text: String) = Msg("user", text)

    private fun assistant(text: String) = Msg("assistant", text)

    private fun tool(text: String) = Msg("tool", text)

    /** 用户消息开启新一轮 */
    private val isNewRound: (Msg) -> Boolean = { it.role == "user" }

    @Test
    fun splitIntoRounds_groupsByUserMessage() {
        val items =
            listOf(
                user("问1"),
                assistant("答1"),
                tool("工具结果"),
                user("问2"),
                assistant("答2"),
            )
        val rounds = ContextManager.splitIntoRounds(items, isNewRound)
        assertEquals(2, rounds.size)
        assertEquals(3, rounds[0].size)
        assertEquals(2, rounds[1].size)
    }

    @Test
    fun splitIntoRounds_leadingToolMessagesStayInFirstRound() {
        // 历史被截断过（只剩工具结果）时，第一轮没有用户消息。
        // 它仍要归到某一轮，不能凭空多出一轮。
        val items = listOf(tool("孤儿工具结果"), assistant("答"))
        val rounds = ContextManager.splitIntoRounds(items, isNewRound)
        assertEquals(1, rounds.size)
        assertEquals(2, rounds[0].size)
    }

    @Test
    fun pack_keepsEverythingWhenShortEnough() {
        val items = (1..5).map { user("问$it") }
        val packed = ContextManager.pack(items, isNewRound, { it.content }, keepRecent = 10)
        assertEquals(5, packed.items.size)
        assertNull(packed.summary)
    }

    @Test
    fun pack_keepsRecentRoundsByRoundNotByCount() {
        // 关键用例：3 轮，但中间那轮有 10 条消息。
        // 按条数截断会只留下 2 轮；按轮次必须留下全部 3 轮。
        val items =
            mutableListOf<Msg>()
        repeat(3) { round ->
            items.add(user("问$round"))
            items.add(assistant("答$round"))
            repeat(10) { items.add(tool("工具结果$round-$it")) }
        }
        val packed = ContextManager.pack(items, isNewRound, { it.content }, keepRecent = 3)
        assertEquals(3, ContextManager.splitIntoRounds(packed.items, isNewRound).size)
        assertNull(packed.summary)
    }

    @Test
    fun pack_summarizesOlderRounds() {
        val items = (1..20).map { user("问$it") }
        val packed = ContextManager.pack(items, isNewRound, { it.content }, keepRecent = 5)
        assertEquals(5, packed.items.size)
        assertNotNull(packed.summary)
        assertTrue(packed.summary!!.contains("问1"))
    }

    @Test
    fun pack_neverLeavesOrphanToolResult() {
        // 造一个「工具结果比保留轮数还多」的历史：
        // 前 3 轮全是工具消息，第 4 轮是用户消息。
        val items =
            mutableListOf<Msg>()
        repeat(3) { round ->
            items.add(user("问$round"))
            repeat(5) { items.add(tool("工具$round-$it")) }
        }
        items.add(user("最后一问"))
        items.add(assistant("最后答"))

        val packed = ContextManager.pack(items, isNewRound, { it.content }, keepRecent = 2)
        // 保留的部分必须是一整个轮次为单位 —— 不能出现「有 tool 却没有它前面的 user」
        val kept = packed.items
        val firstKeptIsTool = kept.first().role == "tool"
        assertTrue(
            "保留部分不能以孤儿工具结果开头",
            !firstKeptIsTool || kept.size == items.size,
        )
    }

    @Test
    fun compress_listsEachMessage() {
        val summary = ContextManager.compress(listOf("用户问了什么", "助手答了什么"))
        assertNotNull(summary)
        assertTrue(summary!!.contains("用户问了什么"))
        assertTrue(summary.contains("助手答了什么"))
    }

    @Test
    fun compress_ofEmpty_isNull() {
        assertNull(ContextManager.compress(emptyList()))
    }

    @Test
    fun compress_ofBlankText_isNull() {
        assertNull(ContextManager.compress(listOf("   ", "\n")))
    }

    @Test
    fun clip_truncatesLongText() {
        val long = "x".repeat(ContextManager.MAX_MESSAGE_CHARS + 100)
        val clipped = ContextManager.clip(long)
        assertTrue(clipped.length < long.length)
        assertTrue(clipped.contains("截断"))
    }

    @Test
    fun clip_keepsShortTextAsIs() {
        assertEquals("短", ContextManager.clip("短"))
    }
}
