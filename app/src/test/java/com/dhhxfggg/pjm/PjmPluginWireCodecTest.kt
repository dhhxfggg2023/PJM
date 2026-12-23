package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import com.dhhxfggg.pjm.domain.util.UiText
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

    @Test
    fun decodeChatFailureAndMalformedJson() {
        assertTrue(PjmPluginWireCodec.decodeChatResult("""{"ok":false,"error":"限流"}""", "p") is AiResult.Failed)
        // 插件返回的 error 是外部原文：以 DynamicString 原样透传，不翻译
        assertEquals(
            UiText.DynamicString("限流"),
            (PjmPluginWireCodec.decodeChatResult("""{"ok":false,"error":"限流"}""", "p") as AiResult.Failed).message,
        )
        // 坏 JSON 属于宿主兜底原因：应是指向资源的 UiText（而不是拼好的中文或外部原文）
        val malformed = (PjmPluginWireCodec.decodeChatResult("not json", "p") as AiResult.Failed).message
        assertTrue("坏 JSON 应映射到宿主资源文案，实际：$malformed", malformed is UiText.StringResource)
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
        assertEquals(UiText.DynamicString("401"), error)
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
