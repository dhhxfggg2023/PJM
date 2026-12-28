package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.ai.PersonaComposer
import com.dhhxfggg.pjm.domain.ai.ToolImage
import com.dhhxfggg.pjm.domain.ai.buildMessages
import com.dhhxfggg.pjm.domain.ai.isEventStream
import com.dhhxfggg.pjm.domain.ai.isInvalidEventStream
import com.dhhxfggg.pjm.domain.ai.isReasoningRejection
import com.dhhxfggg.pjm.domain.ai.mood.MoodParser
import com.dhhxfggg.pjm.domain.ai.mood.MoodPrompt
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import com.dhhxfggg.pjm.domain.ai.sanitizeDelta
import com.dhhxfggg.pjm.domain.ai.serverErrorInBody
import com.dhhxfggg.pjm.domain.ai.serverErrorOf
import com.dhhxfggg.pjm.domain.ai.shouldRetryWithoutVision
import com.dhhxfggg.pjm.domain.ai.shouldSkipVariant
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** RemoteAiProtocol 的消息装配、错误识别、视觉降级与语气/人格拼装契约（纯 JVM）。 */
class RemoteAiProtocolPureJvmTest {
    private fun JsonArray.role(index: Int): String =
        this[index]
            .jsonObject
            .getValue("role")
            .jsonPrimitive.content

    private fun JsonArray.content(index: Int): String =
        this[index]
            .jsonObject
            .getValue("content")
            .jsonPrimitive.content

    private fun JsonArray.parts(index: Int): JsonArray = this[index].jsonObject.getValue("content").jsonArray

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

    private fun responseWith(contentType: String?): Response =
        Response
            .Builder()
            .request(Request.Builder().url("http://localhost/").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(if (contentType == null) null else "".toResponseBody(contentType.toMediaType()))
            .build()

    @Test
    fun sanitizeDeltaDropsOnlyAnIsolatedLiteralNull() {
        assertEquals("", sanitizeDelta("null"))
        assertEquals("", sanitizeDelta("NULL"))
        assertEquals("", sanitizeDelta("Null"))
        assertEquals(" null", sanitizeDelta(" null"))
        assertEquals("nullnull", sanitizeDelta("nullnull"))
        assertEquals("hello", sanitizeDelta("hello"))
        assertEquals("", sanitizeDelta(""))
    }

    @Test
    fun serverErrorOfHandlesObjectStringNullBlankAndLongMessages() {
        val objectError = Json.parseToJsonElement("""{"error":{"message":" 模型不存在 ","type":"x"}}""").jsonObject
        assertEquals(" 模型不存在 ", serverErrorOf(objectError))
        assertEquals("quota exceeded", serverErrorOf(Json.parseToJsonElement("""{"error":"quota exceeded"}""").jsonObject))
        assertNull(serverErrorOf(Json.parseToJsonElement("""{"error":null}""").jsonObject))
        assertNull(serverErrorOf(Json.parseToJsonElement("""{"choices":[]}""").jsonObject))
        val blankMessage = serverErrorOf(Json.parseToJsonElement("""{"error":{"message":"  ","code":4001}}""").jsonObject)
        assertNotNull(blankMessage)
        assertTrue(blankMessage!!.contains("4001"))
        val long = serverErrorOf(Json.parseToJsonElement("""{"error":{"message":"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"}}""").jsonObject)
        assertEquals(300, long!!.length)
        assertNull(serverErrorInBody("""{"error":{"message":"m"}} trailing"""))
        assertEquals("m", serverErrorInBody("""{"error":{"message":"m"}}"""))
    }

    @Test
    fun invalidEventStreamDependsOnIOExceptionAndMessage() {
        assertTrue(isInvalidEventStream(IOException("Invalid content-type: application/json")))
        assertTrue(isInvalidEventStream(IOException("CONTENT-TYPE mismatch")))
        assertFalse(isInvalidEventStream(IOException("timeout")))
        assertFalse(isInvalidEventStream(RuntimeException("Invalid content-type")))
        assertFalse(isInvalidEventStream(null))
    }

    @Test
    fun responseIsEventStreamChecksBodyContentTypeOnly() {
        assertTrue(responseWith("text/event-stream").isEventStream())
        assertTrue(responseWith("text/event-stream; charset=utf-8").isEventStream())
        assertTrue(responseWith("TEXT/EVENT-STREAM").isEventStream())
        assertFalse(responseWith("application/json").isEventStream())
        assertFalse(responseWith("text/plain").isEventStream())
        assertFalse(responseWith(null).isEventStream())
    }

    @Test
    fun reasoningRejectionStaysNarrowAndSkipRuleIsConsistent() {
        assertTrue(isReasoningRejection("REASONING_EFFORT is not supported"))
        assertFalse(isReasoningRejection("工具清单被拒"))
        assertFalse(isReasoningRejection("The reasoning_content in thinking mode must be passed back"))
        assertFalse(isReasoningRejection("reasoning_content missing"))
        assertTrue(shouldSkipVariant(withReasoning = true, skipReasoning = true))
        assertFalse(shouldSkipVariant(withReasoning = false, skipReasoning = true))
        assertFalse(shouldSkipVariant(withReasoning = true, skipReasoning = false))
    }

    @Test
    fun plainRequestBecomesSystemHistoryAndCurrentInput() {
        val request =
            AiRequest(
                task = AiTask.QA,
                prompt = "SYS",
                history = listOf(AiMessage("user", "u1"), AiMessage("assistant", "a1")),
                inputText = "now",
            )
        val messages = buildMessages(request)
        assertEquals(listOf("system", "user", "assistant", "user"), messages.map { it.jsonObject.str("role") })
        assertEquals(listOf("SYS", "u1", "a1", "now"), messages.map { it.jsonObject.str("content") })
        assertFalse(messages[2].jsonObject.containsKey("reasoning_content"))

        val echo = buildMessages(request, echoReasoning = true)
        assertEquals("", echo[2].jsonObject.str("reasoning_content"))
        assertFalse(echo[1].jsonObject.containsKey("reasoning_content"))

        val blankInput = buildMessages(request.copy(inputText = "  "))
        assertEquals(3, blankInput.size)
        val noInput = buildMessages(request.copy(inputText = null))
        assertEquals(3, noInput.size)
    }

    @Test
    fun assistantReasoningIsEchoedOnlyWhenEnabled() {
        val request =
            AiRequest(
                task = AiTask.QA,
                prompt = "SYS",
                history = listOf(AiMessage("user", "q"), AiMessage("assistant", "answer", reasoning = "why")),
            )
        val noEcho = buildMessages(request)
        assertFalse(noEcho[2].jsonObject.containsKey("reasoning_content"))
        val echo = buildMessages(request, echoReasoning = true)
        assertEquals("why", echo[2].jsonObject.str("reasoning_content"))
        val missing =
            buildMessages(
                AiRequest(task = AiTask.QA, prompt = "SYS", history = listOf(AiMessage("assistant", "answer"))),
                echoReasoning = true,
            )
        assertEquals("", missing[1].jsonObject.str("reasoning_content"))
    }

    @Test
    fun consecutiveToolResultsShareOneSynthesizedAssistantMessage() {
        val request =
            AiRequest(
                task = AiTask.QA,
                prompt = "SYS",
                history =
                    listOf(
                        AiMessage("user", "q"),
                        AiMessage("tool", "data-1", toolCallId = "c1", toolName = "read", reasoning = "think"),
                        AiMessage("tool", "data-2", toolCallId = "c2", toolName = "list", reasoning = "think"),
                        AiMessage("assistant", "done", reasoning = "final"),
                    ),
            )
        val messages = buildMessages(request, echoReasoning = true)
        assertEquals(listOf("system", "user", "assistant", "tool", "tool", "assistant"), messages.map { it.jsonObject.str("role") })
        val synthetic = messages[2].jsonObject
        assertEquals("", synthetic.str("content"))
        assertEquals("think", synthetic.str("reasoning_content"))
        val calls = synthetic.getValue("tool_calls").jsonArray
        assertEquals(2, calls.size)
        assertEquals("c1", calls[0].jsonObject.str("id"))
        assertEquals("function", calls[0].jsonObject.str("type"))
        val fn0 = calls[0].jsonObject.getValue("function").jsonObject
        assertEquals("read", fn0.str("name"))
        assertEquals("{}", fn0.str("arguments"))
        assertEquals(
            "list",
            calls[1]
                .jsonObject
                .getValue("function")
                .jsonObject
                .str("name"),
        )
        assertEquals("data-1", messages[3].jsonObject.str("content"))
        assertEquals("c1", messages[3].jsonObject.str("tool_call_id"))
        assertEquals("data-2", messages[4].jsonObject.str("content"))
        assertEquals("c2", messages[4].jsonObject.str("tool_call_id"))
        assertEquals("final", messages[5].jsonObject.str("reasoning_content"))

        val noEcho = buildMessages(request, echoReasoning = false)
        assertFalse(noEcho[2].jsonObject.containsKey("reasoning_content"))
        assertEquals("", noEcho[2].jsonObject.str("content"))
        assertEquals(2, noEcho.filter { it.jsonObject.str("role") == "tool" }.size)
    }

    @Test
    fun toolResultsDegradeWhenTheyCannotBeReplayed() {
        fun rolesViaReplayFalse(): JsonArray =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "SYS",
                    history = listOf(AiMessage("tool", "out", toolCallId = "c1", toolName = "read")),
                ),
                replayToolCalls = false,
            )

        val noTools = rolesViaReplayFalse()
        assertEquals(2, noTools.size)
        assertEquals("assistant", noTools[1].jsonObject.str("role"))
        assertTrue(noTools[1].jsonObject.str("content").contains("read"))
        assertFalse(noTools[1].jsonObject.containsKey("tool_calls"))
        assertFalse(noTools.any { it.jsonObject.str("role") == "tool" })

        // 带 tools 且要求回传推理，但历史里没有推理过程：整组退化，仍不伪造 tool 消息
        val missingReasoning =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "SYS",
                    history = listOf(AiMessage("tool", "out", toolCallId = "c1", toolName = "read")),
                ),
                echoReasoning = true,
            )
        assertEquals(2, missingReasoning.size)
        assertEquals("assistant", missingReasoning[1].jsonObject.str("role"))
        assertFalse(missingReasoning[1].jsonObject.containsKey("tool_calls"))
        assertFalse(missingReasoning[1].jsonObject.containsKey("reasoning_content"))

        // 空白推理同样不算可回放
        val blankReasoning =
            buildMessages(
                AiRequest(
                    task = AiTask.QA,
                    prompt = "SYS",
                    history = listOf(AiMessage("tool", "out", toolCallId = "c1", toolName = "read", reasoning = "  ")),
                ),
                echoReasoning = true,
            )
        assertFalse(blankReasoning.any { it.jsonObject.str("role") == "tool" })
    }

    @Test
    fun legacyToolResultWithoutCallIdBecomesExplicitAssistantNotice() {
        val request =
            AiRequest(
                task = AiTask.QA,
                prompt = "SYS",
                history = listOf(AiMessage("tool", "orphan", toolName = "legacy")),
            )
        val plain = buildMessages(request)
        assertEquals(2, plain.size)
        assertEquals("assistant", plain[1].jsonObject.str("role"))
        assertTrue(plain[1].jsonObject.str("content").contains("缺少调用标识"))
        assertFalse(plain[1].jsonObject.containsKey("reasoning_content"))
        val echo = buildMessages(request, echoReasoning = true)
        assertEquals("", echo[1].jsonObject.str("reasoning_content"))
        val blankId = buildMessages(request.copy(history = listOf(AiMessage("tool", "orphan", toolCallId = " ", toolName = "legacy"))))
        assertTrue(blankId[1].jsonObject.str("content").contains("缺少调用标识"))
    }

    @Test
    fun visionInputsMergeIntoOneMultimodalUserMessageWithUnwrappedBase64() {
        val request =
            AiRequest(
                task = AiTask.QA,
                prompt = "SYS",
                history = listOf(AiMessage("user", "看图"), AiMessage("assistant", "ok")),
                inputText = "看图",
                inputImage = byteArrayOf(9, 9),
                inputMimeType = "image/jpg",
                inputImages = listOf(ToolImage(byteArrayOf(4, 5), "image/png")),
            )
        val messages = buildMessages(request)
        assertEquals(listOf("system", "assistant", "user"), messages.map { it.jsonObject.str("role") })
        assertEquals("ok", messages[1].jsonObject.str("content"))
        val parts = messages.parts(2)
        assertEquals(3, parts.size)
        assertEquals("text", parts[0].jsonObject.str("type"))
        assertEquals("看图", parts[0].jsonObject.str("text"))
        assertEquals("image_url", parts[1].jsonObject.str("type"))
        assertEquals(
            "data:image/jpg;base64,CQk=",
            parts[1]
                .jsonObject
                .getValue("image_url")
                .jsonObject
                .str("url"),
        )
        assertEquals("image_url", parts[2].jsonObject.str("type"))
        assertEquals(
            "data:image/png;base64,BAU=",
            parts[2]
                .jsonObject
                .getValue("image_url")
                .jsonObject
                .str("url"),
        )

        val defaultMime = buildMessages(request.copy(inputMimeType = " "))
        assertEquals(
            "data:image/jpeg;base64,CQk=",
            defaultMime
                .parts(2)[1]
                .jsonObject
                .getValue("image_url")
                .jsonObject
                .str("url"),
        )

        val blankInput = buildMessages(request.copy(inputText = "  "))
        // inputText 空白时历史消息不会被去重，多模态消息只含图片
        assertEquals(listOf("system", "user", "assistant", "user"), blankInput.map { it.jsonObject.str("role") })
        assertEquals(2, blankInput.parts(3).size)
        assertEquals("image_url", blankInput.parts(3)[0].jsonObject.str("type"))
    }

    @Test
    fun onlyTheLastMatchingUserTurnIsDeduplicatedWhenImagesAreSent() {
        val request =
            AiRequest(
                task = AiTask.QA,
                prompt = "SYS",
                history = listOf(AiMessage("user", "q"), AiMessage("assistant", "a"), AiMessage("user", "q")),
                inputText = "q",
                inputImages = listOf(ToolImage(byteArrayOf(1), "image/png")),
            )
        val messages = buildMessages(request)
        assertEquals(listOf("system", "user", "assistant", "user"), messages.map { it.jsonObject.str("role") })
        assertEquals("q", messages[1].jsonObject.str("content"))
        val parts = messages.parts(3)
        assertEquals(2, parts.size)
        assertEquals("q", parts[0].jsonObject.str("text"))
        assertEquals(
            "data:image/png;base64,AQ==",
            parts[1]
                .jsonObject
                .getValue("image_url")
                .jsonObject
                .str("url"),
        )

        val noText = buildMessages(request.copy(inputText = null))
        assertEquals(listOf("system", "user", "assistant", "user", "user"), noText.map { it.jsonObject.str("role") })
        assertEquals(1, noText.parts(4).size)
    }

    @Test
    fun fileIdsAndImagesAreEmittedAsContentPartsInOrder() {
        val request =
            AiRequest(
                task = AiTask.QA,
                prompt = "SYS",
                history =
                    listOf(
                        AiMessage("user", "doc", fileIds = listOf("f1", "f2"), images = listOf(ToolImage(byteArrayOf(7), "image/png"))),
                        AiMessage("assistant", "tool pic", images = listOf(ToolImage(byteArrayOf(8), "image/jpeg"))),
                    ),
            )
        val messages = buildMessages(request)
        assertEquals(listOf("system", "user", "user"), messages.map { it.jsonObject.str("role") })
        val parts = messages.parts(1)
        assertEquals(4, parts.size)
        assertEquals("text", parts[0].jsonObject.str("type"))
        assertEquals("doc", parts[0].jsonObject.str("text"))
        assertEquals("file", parts[1].jsonObject.str("type"))
        assertEquals(
            "f1",
            parts[1]
                .jsonObject
                .getValue("file")
                .jsonObject
                .str("file_id"),
        )
        assertEquals(
            "f2",
            parts[2]
                .jsonObject
                .getValue("file")
                .jsonObject
                .str("file_id"),
        )
        assertEquals(
            "data:image/png;base64,Bw==",
            parts[3]
                .jsonObject
                .getValue("image_url")
                .jsonObject
                .str("url"),
        )
        val onlyImage = messages.parts(2)
        assertEquals(2, onlyImage.size)
        assertEquals("tool pic", onlyImage[0].jsonObject.str("text"))
        assertEquals(
            "data:image/jpeg;base64,CA==",
            onlyImage[1]
                .jsonObject
                .getValue("image_url")
                .jsonObject
                .str("url"),
        )

        val blankText = buildMessages(request.copy(history = listOf(AiMessage("user", " ", fileIds = listOf("f1")))))
        val blankParts = blankText.parts(1)
        assertEquals(1, blankParts.size)
        assertEquals("file", blankParts[0].jsonObject.str("type"))
    }

    @Test
    fun visionRetryRequiresFailureRejectionAndImages() {
        val failed = AiResult.Failed(UiText.DynamicString("bad request"))
        val unavailable = AiResult.Unavailable(UiText.DynamicString("none"))
        val success = AiResult.Success("ok")
        val withImage = AiRequest(task = AiTask.QA, prompt = "p", inputImage = byteArrayOf(1))
        val withHistoryImage = AiRequest(task = AiTask.QA, prompt = "p", history = listOf(AiMessage("user", "x", images = listOf(ToolImage(byteArrayOf(1), "image/png")))))
        val plain = AiRequest(task = AiTask.QA, prompt = "p")

        assertTrue(shouldRetryWithoutVision(failed, lastRejected = true, request = withImage))
        assertTrue(shouldRetryWithoutVision(unavailable, lastRejected = true, request = withHistoryImage))
        assertTrue(withHistoryImage.hasImages)
        assertFalse(shouldRetryWithoutVision(success, lastRejected = true, request = withImage))
        assertFalse(shouldRetryWithoutVision(failed, lastRejected = false, request = withImage))
        assertFalse(shouldRetryWithoutVision(failed, lastRejected = true, request = plain))
        val removed = withImage.withoutImages("看不到图")
        assertFalse(removed.hasImages)
        assertTrue(removed.prompt.contains("看不到图"))
    }

    @Test
    fun moodPromptRendersOnlyFreshStatesWithinBudget() {
        val state = MoodState(label = "疲惫", tone = "安慰", confidence = 0.8, createdAt = 1_000L)
        assertNull(MoodPrompt.render(null, now = 2_000L))
        assertNull(MoodPrompt.render(state, now = 1_000L + MoodState.TTL_MS))
        assertNull(MoodPrompt.render(state.copy(createdAt = 2_000L), now = 1_000L))
        val block = MoodPrompt.render(state, now = 2_000L)
        assertNotNull(block)
        assertTrue(block!!.contains("疲惫"))
        assertTrue(block.contains("0.80"))
        assertTrue(block.contains("安慰"))
        assertTrue(block.contains("推断"))
        val header = block.substringBefore("\n【推断的语气】")
        val shortCandidate = header + "\n【推断的语气】" + state.label
        val short = MoodPrompt.render(state, now = 2_000L, maxTokens = ContextManager.estimateTokens(shortCandidate))
        assertNotNull("预算只够短版时应退回只含推断标签的版本", short)
        assertEquals(shortCandidate, short)
        assertFalse(short!!.contains("建议语气"))
        assertNull(MoodPrompt.render(state, now = 2_000L, maxTokens = 0))
    }

    @Test
    fun moodParserAndPersonaComposerFollowTheirContracts() {
        val parsed = MoodParser.parse("MOOD: 焦虑\nTONE: 冷静\nCONFIDENCE: 85%", now = 100L)
        assertNotNull(parsed)
        assertEquals("焦虑", parsed!!.label)
        assertEquals("冷静", parsed.tone)
        assertEquals(0.85, parsed.confidence, 0.0001)
        assertNull(MoodParser.parse("NONE", now = 100L))
        assertNull(MoodParser.parse("CONFIDENCE: 0.9", now = 100L))
        assertEquals("base", PersonaComposer.compose("base", AiPersona(prompt = "  ")))
        assertEquals("base\n\n## 说话风格与约束\n简洁", PersonaComposer.compose("base", AiPersona(prompt = " 简洁 ")))
    }
}
