package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.ai.ToolImage
import com.dhhxfggg.pjm.domain.ai.buildMessages
import com.dhhxfggg.pjm.domain.ai.toMessage
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
 *
 * ### 为什么需要 Robolectric
 * 纯 JVM 测试里 `android.util.Base64` 是个空壳，一调就抛
 * 「not mocked」。图片装配路径必然要编码 base64，所以这一组跑在 Robolectric 下。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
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

    /**
     * 图文必须合并成**同一条** user 消息，且问题只出现一次。
     *
     * OpenAI 多模态协议里，`content` 数组的各 part 属于同一次发言；
     * 拆成「一条文本 + 一条图片」会变成两次发言，模型会把它们当成两句话。
     * 而文本若同时出现在 history 里，问题还会被重复一遍。
     */
    @Test
    fun imageAndTextAreSentAsOneUserMessage() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system prompt",
                    history = emptyList(),
                    inputText = "这张图里是什么",
                    inputImage = byteArrayOf(1, 2, 3),
                    inputMimeType = "image/png",
                ),
            ).jsonArray

        // 一条 system + 一条 user，没有第二条纯文本 user
        assertEquals(2, messages.size)

        val userMessages = messages.filter { it.jsonObject["role"]?.jsonPrimitive?.content == "user" }
        assertEquals("问题被发了两遍", 1, userMessages.size)

        // 那一条 user 的 content 是数组，含一段文本 + 一张图
        val parts = userMessages.single().jsonObject["content"]!!.jsonArray
        assertEquals(2, parts.size)
        assertEquals("text", parts[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("这张图里是什么", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[1].jsonObject["type"]!!.jsonPrimitive.content)
    }

    /**
     * 有图时，本轮提问**只**随图发出；history 里那条同内容的消息不重复。
     *
     * 这是上一条测试守不住的真实场景：`inputText` 由生产代码填，
     * 而本轮用户消息同时也已落库、会出现在 history 里。
     * 若装配时两边都带上，模型收到的是两条 user 消息、同一句话。
     */
    @Test
    fun imageRoundDropsDuplicateHistoryText() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system prompt",
                    // history 里已有本轮那条提问（生产路径就是这样：先落库再装配）
                    history = listOf(AiMessage(role = "user", content = "这是什么")),
                    inputText = "这是什么",
                    inputImage = byteArrayOf(9, 9),
                    inputMimeType = "image/png",
                ),
            ).jsonArray

        val userMessages = messages.filter { it.jsonObject["role"]?.jsonPrimitive?.content == "user" }
        assertEquals("本轮提问被发了两次", 1, userMessages.size)
        // 那一条必须是图文数组，而不是纯文本
        val parts = userMessages.single().jsonObject["content"]!!.jsonArray
        assertEquals(2, parts.size)
    }

    /**
     * 工具看图的结果：带 images 的消息渲染成一条多模态 user 消息，
     * content 是「文字 + N 张图」的数组，模型能真正看到这些图。
     */
    @Test
    fun toolImagesAreRenderedAsMultimodalUserMessage() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system prompt",
                    history =
                        listOf(
                            AiMessage(
                                role = "user",
                                content = "以下是工具刚取回的图片",
                                images =
                                    listOf(
                                        ToolImage(byteArrayOf(1, 2, 3), "image/png"),
                                        ToolImage(byteArrayOf(4, 5, 6), "image/jpeg"),
                                    ),
                            ),
                        ),
                ),
            ).jsonArray

        val userMessages = messages.filter { it.jsonObject["role"]?.jsonPrimitive?.content == "user" }
        assertEquals(1, userMessages.size)
        val parts = userMessages.single().jsonObject["content"]!!.jsonArray
        // 一段文字 + 两张图 = 3 个 part
        assertEquals(3, parts.size)
        assertEquals("text", parts[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[2].jsonObject["type"]!!.jsonPrimitive.content)
        val imageUrlPart = parts[1].jsonObject["image_url"]!!.jsonObject
        val url = imageUrlPart["url"]!!.jsonPrimitive.content
        assertTrue(url.startsWith("data:image/png;base64,"))
    }

    /** 没有图时行为不变：文本仍是一条普通的纯文本 user 消息 */
    @Test
    fun textOnlyStaysPlainStringContent() {
        val messages =
            buildMessages(
                AiRequest(task = AiTask.QA, prompt = "system prompt", history = emptyList(), inputText = "你好"),
            ).jsonArray

        assertEquals(2, messages.size)
        assertEquals("你好", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
    }

    /**
     * 带工具时，合成的 assistant(tool_calls) 必须回填 `reasoning_content`。
     *
     * 这是 DeepSeek 思考模式的硬要求：请求带 `tools` 时，每一轮 assistant 的
     * `reasoning_content` 都要回传，漏了就 400 ——
     * 「The `reasoning_content` in the thinking mode must be passed back to the API」。
     * 本项目不落库那条 assistant，推理过程存在配对的工具行上。
     */
    @Test
    fun assistantToolCallCarriesReasoningContent() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system prompt",
                    history =
                        listOf(
                            AiMessage(role = "user", content = "q"),
                            AiMessage(
                                role = "tool",
                                content = "log data",
                                toolCallId = "call_1",
                                toolName = "read_app_log",
                                reasoning = "我得先读日志才能回答",
                            ),
                        ),
                ),
                echoReasoning = true,
            ).jsonArray

        val assistant = messages[2].jsonObject
        assertEquals("assistant", assistant["role"]!!.jsonPrimitive.content)
        assertEquals(
            "我得先读日志才能回答",
            assistant["reasoning_content"]!!.jsonPrimitive.content,
        )
    }

    /**
     * 最终回答（没有 tool_calls 的那条）同样要回填 —— 官方文档明确写了
     * 「even for turns where the model did not perform a tool call」。
     */
    @Test
    fun plainAssistantMessageCarriesReasoningContentWhenToolsPresent() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system",
                    history =
                        listOf(
                            AiMessage(role = "user", content = "q"),
                            AiMessage(role = "assistant", content = "a", reasoning = "先算一下"),
                            AiMessage(role = "user", content = "q2"),
                        ),
                ),
                echoReasoning = true,
            ).jsonArray

        val assistant = messages[2].jsonObject
        assertEquals("先算一下", assistant["reasoning_content"]!!.jsonPrimitive.content)
    }

    /** 不带工具时不发这个非标准字段：别的网关可能不认识它 */
    @Test
    fun reasoningContentIsOmittedWhenToolsAbsent() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system",
                    history =
                        listOf(
                            AiMessage(role = "user", content = "q"),
                            AiMessage(role = "assistant", content = "a", reasoning = "先算一下"),
                        ),
                ),
            ).jsonArray

        val assistant = messages[2].jsonObject
        assertNull(assistant["reasoning_content"])
    }

    /**
     * 聊天附件走 `inputImages`，必须真的发出去。
     *
     * 这条守的是一个**曾经完全失效**的通道：装配时把附件合并进了 `visionImages`，
     * 发送时却只看 `request.inputImage` —— 用户发的每张图都被静默丢弃，
     * 模型看不到图却仍被当成「带了图」。
     */
    @Test
    fun inputImagesFromAttachmentsAreSent() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system prompt",
                    history = listOf(AiMessage(role = "user", content = "这两张图有什么区别")),
                    inputText = "这两张图有什么区别",
                    inputImages =
                        listOf(
                            ToolImage(byteArrayOf(1, 2, 3), "image/png"),
                            ToolImage(byteArrayOf(4, 5, 6), "image/jpeg"),
                        ),
                ),
            ).jsonArray

        // history 里那条同内容的提问被合并，所以只有 system + 一条 user
        assertEquals(2, messages.size)
        val parts = messages[1].jsonObject["content"]!!.jsonArray
        assertEquals(3, parts.size)
        assertEquals("text", parts[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[2].jsonObject["type"]!!.jsonPrimitive.content)
    }

    /**
     * 请求不带 tools 时，历史里的工具段不能回放成 tool_calls / role=tool。
     *
     * 降级阶梯的 no-tools 档只删了 `tools` 字段，却继续回放工具协议 ——
     * DeepSeek 思考模式会因此回 400「reasoning_content 必须回传」，
     * 把最初真正的拒绝原因整个盖掉。
     */
    @Test
    fun toolsAbsentMeansToolHistoryIsNotReplayed() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system",
                    history =
                        listOf(
                            AiMessage(role = "user", content = "q"),
                            AiMessage(
                                role = "tool",
                                content = "log data",
                                toolCallId = "call_1",
                                toolName = "read_app_log",
                                reasoning = "先读日志",
                            ),
                            AiMessage(role = "assistant", content = "a"),
                        ),
                ),
                echoReasoning = false,
                replayToolCalls = false,
            ).jsonArray

        val roles = messages.map { it.jsonObject["role"]!!.jsonPrimitive.content }
        assertTrue(roles.none { it == "tool" })
        val notes = messages.filter { it.jsonObject["role"]!!.jsonPrimitive.content == "assistant" }
        assertEquals("工具段应退化成一条说明", 2, notes.size)
        val noteText = notes[0].jsonObject["content"]!!.jsonPrimitive.content
        assertTrue(noteText.contains("read_app_log"))
        assertNull(notes[0].jsonObject["tool_calls"])
        assertNull(notes[0].jsonObject["reasoning_content"])
        assertTrue(messages.none { it.jsonObject["reasoning_content"] != null })
    }

    /** 老数据没有推理过程时发空串：服务端校验的是「字段有没有回传」，不是内容 */
    @Test
    fun assistantWithoutStoredReasoningSendsEmptyString() {
        val messages =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "system",
                    history =
                        listOf(
                            AiMessage(role = "user", content = "q"),
                            AiMessage(role = "tool", content = "d", toolCallId = "c1", toolName = "list_cabinet"),
                        ),
                ),
                echoReasoning = true,
            ).jsonArray

        // 拿不到推理过程时，这一组工具消息整体退化成一条普通 assistant 文本：
        // 没有 tool_calls 就不会触发「必须回传 reasoning_content」的校验。
        // 实机见到过：历史里有这种行时，同一句话必定 400，换新会话就正常。
        assertEquals(3, messages.size)
        val note = messages[2].jsonObject
        assertEquals("assistant", note["role"]!!.jsonPrimitive.content)
        assertNull(note["tool_calls"])
        assertNull(note["reasoning_content"])
        assertTrue(note["content"]!!.jsonPrimitive.content.contains("list_cabinet"))
    }
}
