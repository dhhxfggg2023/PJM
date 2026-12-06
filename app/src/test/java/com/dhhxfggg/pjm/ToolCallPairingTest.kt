package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.ai.buildMessages
import com.dhhxfggg.pjm.domain.ai.toMessage
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具结果「配对」的测试。
 *
 * ### 这组测试守的是什么
 * OpenAI 协议规定：`role=tool` 的消息只能作为对**上一条 assistant 消息里
 * 某个 tool_calls 条目**的回答。缺了那条 assistant 消息时，网关**不报错**，
 * 而是静默丢掉 tool 消息 —— 实机复现过：模型因此完全看不到工具结果，
 * 回答「我无法查看日志」，而工具明明跑成功了、库里也存着完整结果。
 *
 * 本项目不落库「提议调工具」的 assistant 消息（对用户没有展示价值），
 * 所以装配请求时必须把它补出来。
 */
class ToolCallPairingTest {
    private fun request(history: List<AiMessage>) = AiRequest(task = AiTask.QA, prompt = "system prompt", history = history)

    @Test
    fun toolMessageCarriesItsName() {
        val entity =
            ChatMessageEntity(
                id = 1,
                sessionId = "s",
                role = "tool",
                content = "data",
                createdAt = 0,
                toolName = "read_app_log",
                toolCallId = "call_1",
            )
        val message = entity.toMessage()
        assertEquals("read_app_log", message.toolName)
        assertEquals("call_1", message.toolCallId)
        assertTrue(message.isToolResult)
    }

    @Test
    fun toolResultGetsPairedAssistantMessage() {
        val messages =
            buildMessages(
                request(
                    listOf(
                        AiMessage(role = "user", content = "q"),
                        AiMessage(role = "tool", content = "log data", toolCallId = "call_1", toolName = "read_app_log"),
                    ),
                ),
            ).jsonArray

        // system, user, assistant(tool_calls), tool
        assertEquals(4, messages.size)
        val assistant = messages[2].jsonObject
        assertEquals("assistant", assistant["role"]!!.jsonPrimitive.content)
        val callId =
            assistant["tool_calls"]!!
                .jsonArray[0]
                .jsonObject["id"]!!
                .jsonPrimitive
                .content
        assertEquals("call_1", callId)

        val tool = messages[3].jsonObject
        assertEquals("tool", tool["role"]!!.jsonPrimitive.content)
        // 这一条是**关键**：两边 id 必须对上
        assertEquals(callId, tool["tool_call_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun assistantToolCallCarriesRealToolName() {
        val messages =
            buildMessages(
                request(
                    listOf(
                        AiMessage(role = "user", content = "q"),
                        AiMessage(role = "tool", content = "d", toolCallId = "c1", toolName = "list_cabinet"),
                    ),
                ),
            ).jsonArray
        val name =
            messages[2]
                .jsonObject["tool_calls"]!!
                .jsonArray[0]
                .jsonObject["function"]!!
                .jsonObject["name"]!!
                .jsonPrimitive
                .content
        // 名字对不上会被网关判成无效请求
        assertEquals("list_cabinet", name)
    }

    @Test
    fun consecutiveToolResultsShareOneAssistantCall() {
        val messages =
            buildMessages(
                request(
                    listOf(
                        AiMessage(role = "user", content = "q"),
                        AiMessage(role = "tool", content = "d1", toolCallId = "c1", toolName = "read_app_log"),
                        AiMessage(role = "tool", content = "d2", toolCallId = "c2", toolName = "list_cabinet"),
                    ),
                ),
            ).jsonArray

        // system, user, assistant(tool_calls=[c1,c2]), tool(c1), tool(c2)
        assertEquals(5, messages.size)
        assertEquals(2, messages[2].jsonObject["tool_calls"]!!.jsonArray.size)
        assertEquals("c1", messages[3].jsonObject["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("c2", messages[4].jsonObject["tool_call_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun noSyntheticAssistantWhenNoToolResults() {
        val messages =
            buildMessages(
                request(
                    listOf(
                        AiMessage(role = "user", content = "q"),
                        AiMessage(role = "assistant", content = "a"),
                    ),
                ),
            ).jsonArray
        // system, user, assistant —— 一条多余的都没有
        assertEquals(3, messages.size)
        assertTrue(messages.none { it.jsonObject["role"]!!.jsonPrimitive.content == "tool" })
    }

    @Test
    fun everyToolMessageIsAnsweredByAPrecedingToolCall() {
        // 通用不变式：任何一条 tool 消息的 tool_call_id，
        // 都必须在它**之前**的某条 assistant tool_calls 里出现过。
        val messages =
            buildMessages(
                request(
                    listOf(
                        AiMessage(role = "user", content = "q1"),
                        AiMessage(role = "tool", content = "d1", toolCallId = "c1", toolName = "t1"),
                        AiMessage(role = "tool", content = "d2", toolCallId = "c2", toolName = "t2"),
                        AiMessage(role = "assistant", content = "mid"),
                        AiMessage(role = "tool", content = "d3", toolCallId = "c3", toolName = "t3"),
                    ),
                ),
            ).jsonArray

        val declared = mutableSetOf<String>()
        messages.forEach { element ->
            val obj = element.jsonObject
            val role = obj["role"]!!.jsonPrimitive.content
            if (role == "assistant") {
                obj["tool_calls"]?.jsonArray?.forEach { call ->
                    declared.add(call.jsonObject["id"]!!.jsonPrimitive.content)
                }
            }
            if (role == "tool") {
                val id = obj["tool_call_id"]!!.jsonPrimitive.content
                assertTrue("tool result $id has no preceding assistant tool_calls", id in declared)
            }
        }
    }

    @Test
    fun toolResultWithoutCallIdDegradesHonestlyInsteadOfVanishing() {
        val messages =
            buildMessages(
                request(
                    listOf(
                        AiMessage(role = "user", content = "q"),
                        // 老数据：没有 toolCallId
                        AiMessage(role = "tool", content = "old tool output", toolName = "list_cabinet"),
                    ),
                ),
            ).jsonArray

        // 不能悄悄丢掉 —— 要留一条说明，模型知道这里曾有工具输出
        val text =
            messages.joinToString {
                it
                    .jsonObject["content"]
                    ?.jsonPrimitive
                    ?.content
                    .orEmpty()
            }
        assertTrue("unpaired tool output should be kept as an explicit note", text.contains("无法配对"))
        assertNotEquals(0, messages.size)
    }
}
