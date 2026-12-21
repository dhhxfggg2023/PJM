package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 宿主 ↔ 插件 JSON 边界的解码守卫：坏 JSON 按失败处理，不能把异常抛进聊天流程。
 */
class PjmPluginWireCodecTest {
    @Test
    fun decodeChatResult() {
        val raw =
            """
            {"ok":true,"text":"你好","reasoning":"想想","toolCalls":[{"id":"1","name":"now","arguments":"{}"}],
             "usage":{"promptTokens":10,"completionTokens":4,"reasoningTokens":2,"cachedTokens":3},"truncated":true}
            """.trimIndent()
        val result = PjmPluginWireCodec.decodeChatResult(raw, "plugin:demo")
        assertTrue(result is AiResult.Success)
        val success = result as AiResult.Success
        assertEquals("你好", success.text)
        assertEquals("想想", success.reasoning)
        assertEquals("plugin:demo", success.providerId)
        assertEquals(1, success.toolCalls.size)
        assertEquals("now", success.toolCalls.first().name)
        assertEquals(10, success.usage.promptTokens)
        assertEquals(4, success.usage.completionTokens)
        assertEquals(2, success.usage.reasoningTokens)
        assertEquals(3, success.usage.cachedTokens)
        assertTrue(success.truncated)
    }

    /**
     * system prompt 必须同时以 "system" 字段下发。
     *
     * 宿主的 prompt 是 system prompt（身份 + 工具信封的安全约束），
     * 而插件侧走 Anthropic 协议：system 是**顶层字段**，不从 messages 里读。
     * 只发 "prompt" 时名字有歧义，插件会当成「用户这句话」直接丢弃 ——
     * 实测就是这个后果：模型既不知道自己在 PJM 里，也收不到工具安全说明。
     */
    @Test
    fun encodeChatArgsSendsSystemPromptUnderBothNames() {
        val request =
            AiRequest(
                task = AiTask.QA,
                prompt = "你是 PJM 资源柜的助手。",
                history = listOf(AiMessage(role = "user", content = "你好")),
            )
        val args = Json.parseToJsonElement(PjmPluginWireCodec.encodeChatArgs("m1", null, request, null)).jsonObject
        assertEquals("你是 PJM 资源柜的助手。", args["prompt"]?.jsonPrimitive?.content)
        assertEquals(
            "插件按 Anthropic 协议只读顶层 system，缺了它 system prompt 整段丢失",
            "你是 PJM 资源柜的助手。",
            args["system"]?.jsonPrimitive?.content,
        )
        assertEquals(4096, args["maxOutputChars"]?.jsonPrimitive?.int)
    }

    @Test
    fun decodeChatFailureAndMalformedJson() {
        assertTrue(PjmPluginWireCodec.decodeChatResult("""{"ok":false,"error":"限流"}""", "p") is AiResult.Failed)
        assertEquals("限流", (PjmPluginWireCodec.decodeChatResult("""{"ok":false,"error":"限流"}""", "p") as AiResult.Failed).message)
        assertTrue(PjmPluginWireCodec.decodeChatResult("not json", "p") is AiResult.Failed)
    }

    @Test
    fun decodeModelsAndEfforts() {
        val raw =
            """
            {"ok":true,"models":[
              {"id":"m1","displayName":"Model One","supportedEfforts":["none","on","default"],"contextWindow":8192,"supportsVision":true},
              {"id":"","displayName":"bad"},
              "not-an-object"
            ]}
            """.trimIndent()
        val (models, error) = PjmPluginWireCodec.decodeModels(raw)
        assertNull(error)
        assertEquals(1, models?.size)
        assertEquals(AiModelEntry(id = "m1", displayName = "Model One", supportedEfforts = listOf(AiReasoningEffort.NONE, AiReasoningEffort.ON, AiReasoningEffort.DEFAULT_TIER), contextWindow = 8192, supportsVision = true), models?.first())
    }

    @Test
    fun decodeModelsFailureAndMalformedJson() {
        val (_, error) = PjmPluginWireCodec.decodeModels("""{"ok":false,"error":"401"}""")
        assertEquals("401", error)
        assertTrue(PjmPluginWireCodec.decodeModels("[]").second != null)
    }

    @Test
    fun decodeAuthDeviceAndPoll() {
        val status = PjmPluginWireCodec.decodeAuthStatus("""{"ok":true,"loggedIn":true,"accountLabel":"a@b"}""")
        assertTrue(status.loggedIn)
        assertEquals("a@b", status.accountLabel)
        assertTrue(PjmPluginWireCodec.decodeAuthStatus("bad").error != null)

        val (device, deviceError) =
            PjmPluginWireCodec.decodeDeviceAuth(
                """{"ok":true,"userCode":"ABCD","verificationUri":"https://example.com/verify","expiresInSec":900,"intervalSec":5}""",
            )
        assertNull(deviceError)
        assertEquals("ABCD", device?.userCode)
        assertEquals("https://example.com/verify", device?.verificationUriComplete)
        assertEquals(900, device?.expiresInSec)
        assertTrue(PjmPluginWireCodec.decodeDeviceAuth("""{"ok":true}""").second != null)

        val poll = PjmPluginWireCodec.decodePoll("""{"ok":true,"status":"pending"}""")
        assertEquals("pending", poll.status)
        assertEquals("error", PjmPluginWireCodec.decodePoll("bad").status)
    }
}
