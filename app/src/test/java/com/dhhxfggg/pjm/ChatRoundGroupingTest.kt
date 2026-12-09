package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.ui.screen.chat.ChatDisplayItem
import com.dhhxfggg.pjm.ui.screen.chat.groupToolRuns
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按轮折叠的分组契约。
 *
 * 一轮里的多个不同工具回执 + 思考过程要合成一行 [RoundProcess]，
 * 放在回答上方；回答正文仍是 Single，且不再重复显示思考过程。
 */
class ChatRoundGroupingTest {
    private fun msg(
        id: Long,
        role: String,
        toolName: String? = null,
        reasoning: String? = null,
    ) = ChatMessageEntity(
        id = id,
        sessionId = "s",
        role = role,
        content = "内容$id",
        createdAt = id,
        toolName = toolName,
        reasoning = reasoning,
    )

    @Test
    fun plainQuestionAnswer_hasNoProcessRow() {
        val items =
            groupToolRuns(
                listOf(
                    msg(1, ChatViewModel.ROLE_USER),
                    msg(2, ChatViewModel.ROLE_ASSISTANT, reasoning = "思考"),
                ),
            )
        // 没有工具回执但有 reasoning：仍算有过程，生成一行摘要
        // 用户提问 + 过程摘要 + 回答 = 3 项
        assertEquals(3, items.size)
        assertTrue(items[0] is ChatDisplayItem.Single)
        assertTrue(items[1] is ChatDisplayItem.RoundProcess)
        assertTrue(items[2] is ChatDisplayItem.Single)
    }

    @Test
    fun multipleDifferentTools_collapseIntoOneRoundProcess() {
        val items =
            groupToolRuns(
                listOf(
                    msg(1, ChatViewModel.ROLE_USER),
                    msg(2, ChatViewModel.ROLE_TOOL, toolName = "list_cabinet"),
                    msg(3, ChatViewModel.ROLE_TOOL, toolName = "read_app_log"),
                    msg(4, ChatViewModel.ROLE_TOOL, toolName = "web_search"),
                    msg(5, ChatViewModel.ROLE_ASSISTANT, reasoning = "想了想"),
                ),
            )
        assertEquals(3, items.size)
        assertTrue(items[0] is ChatDisplayItem.Single)
        val process = items[1] as ChatDisplayItem.RoundProcess
        assertEquals(3, process.tools.size)
        assertEquals("想了想", process.reasoning)
        assertEquals(4, process.stepCount) // 3 工具 + 1 思考
        val answer = items[2] as ChatDisplayItem.Single
        assertTrue("思考已收进摘要，回答不重复显示", answer.hideReasoning)
    }

    @Test
    fun twoRounds_areGroupedIndependently() {
        val items =
            groupToolRuns(
                listOf(
                    msg(1, ChatViewModel.ROLE_USER),
                    msg(2, ChatViewModel.ROLE_TOOL, toolName = "tool_a"),
                    msg(3, ChatViewModel.ROLE_ASSISTANT),
                    msg(4, ChatViewModel.ROLE_USER),
                    msg(5, ChatViewModel.ROLE_TOOL, toolName = "tool_b"),
                    msg(6, ChatViewModel.ROLE_ASSISTANT),
                ),
            )
        val processes = items.filterIsInstance<ChatDisplayItem.RoundProcess>()
        assertEquals("两轮各一行摘要", 2, processes.size)
        assertEquals("tool_a", processes[0].tools.single().toolName)
        assertEquals("tool_b", processes[1].tools.single().toolName)
    }

    @Test
    fun pureQuestionWithNoProcess_staysSingle() {
        val items = groupToolRuns(listOf(msg(1, ChatViewModel.ROLE_USER)))
        assertEquals(1, items.size)
        assertTrue(items.single() is ChatDisplayItem.Single)
    }
}
