package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiEngine
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.ai.RegistryAiEngine
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale

/**
 * AI 调用链路的失败/不可用原因：**类型化 + 可延迟本地化**。
 *
 * 回归点：此前这些文案以拼好的中文 String 存在 domain/ai 的返回值里，
 * 英文界面下在聊天错误卡、不可用空态里仍然显示中文。
 * 现在领域层只产出 [UiText]（资源 id / 模板 + 原始参数 / 外部原文），
 * 界面按当前语言解析；这里直接对「中文 / 英文两种 Context 的解析结果」做断言。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiFailureTextTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun localized(locale: Locale): Context {
        val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
        return app.createConfigurationContext(config)
    }

    private fun assertNoChinese(text: String) {
        assertFalse("英文界面不应出现中文，实际：$text", text.any { it in '\u4e00'..'\u9fff' })
    }

    private fun zh(text: UiText): String = text.asString(localized(Locale.SIMPLIFIED_CHINESE))

    private fun en(text: UiText): String = text.asString(localized(Locale.ENGLISH))

    // ---- AiCapabilities / AiResult 的返回类型 ----

    @Test
    fun capabilitiesReasonsAreTypedAndLocalized() {
        val registry = AiProviderRegistry()
        val engine: AiEngine = RegistryAiEngine(registry)
        val caps = runBlocking { engine.capabilities() }
        val reason = caps.reason
        assertTrue("未注册提供方的原因应是资源文案，实际：$reason", reason is UiText.StringResource)
        assertEquals("未注册任何 AI 提供方", zh(reason!!))
        assertEquals("No AI provider is registered", en(reason))

        val result = runBlocking { engine.generate(AiRequest(AiTask.QA, "hi")) }
        val unavailable = result as AiResult.Unavailable
        assertEquals(reason, unavailable.reason)
        assertEquals(zh(reason), zh(unavailable.reason))
    }

    // ---- 服务端错误：逐字保留中文，英文下不再夹中文 ----

    @Test
    fun serverMessageKeepsOriginalChineseCopy() {
        val cases =
            listOf(
                Triple(400, "tools are not supported", "这个模型可能不支持工具调用（已自动改用不带工具的请求再试）"),
                Triple(400, "max_completion_tokens unknown", "服务不接受 max_tokens；已自动改用不带 max_tokens 的请求再试"),
                Triple(
                    400,
                    "reasoning_content missing",
                    "网关要求把上一轮的推理过程（reasoning_content）原样回传；本轮已补齐，仍失败的话换一个非思考模型试",
                ),
                Triple(400, "reasoning_effort invalid", "这个模型不支持所选思考强度，请在模型列表里改成「不指定」"),
                Triple(401, "", "API Key 无效或没有权限，请到设置里重新填写"),
                Triple(403, "", "API Key 无效或没有权限，请到设置里重新填写"),
                Triple(
                    404,
                    "",
                    "接口地址不对：填服务商给的 base_url（例如 https://api.deepseek.com），程序会接 /chat/completions；不要自行补 /v1，除非服务商明确要求",
                ),
                Triple(413, "", "上下文太长，试试新建一个会话"),
                Triple(429, "", "请求太频繁或额度用完了"),
                Triple(502, "", "服务端出错了，稍后重试"),
            )
        cases.forEach { (code, detail, hint) ->
            val text = AiFailureMessages.serverMessage(code, detail)
            val zhText = zh(text)
            val enText = en(text)
            assertTrue("中文模板应保留原措辞，code=$code 实际：$zhText", zhText.contains(hint))
            assertNoChinese(enText)
            assertTrue("应带上状态码，实际：$enText", enText.contains(code.toString()))
        }
    }

    @Test
    fun serverMessageEmbedsRawBodyWithoutFormattingIt() {
        // 原文里的 % 与 $ 不能被当作格式符：否则 String.format 会抛异常或吃掉内容
        val raw = "bad field 100% reason: %s %1\$s cost=\$5"
        val text = AiFailureMessages.serverMessage(429, raw)
        val zhText = zh(text)
        val enText = en(text)
        assertTrue("服务端原文应原样出现在中文提示里，实际：$zhText", zhText.contains(raw))
        assertTrue("服务端原文应原样出现在英文提示里，实际：$enText", enText.contains(raw))
        assertTrue(zhText.contains("原文："))
        assertTrue(enText.contains("raw:"))
    }

    @Test
    fun serverMessageWithHintAndRawBodyUsesBoth() {
        val text = AiFailureMessages.serverMessage(401, "invalid api key")
        assertEquals("服务返回 401：API Key 无效或没有权限，请到设置里重新填写（原文：invalid api key）", zh(text))
        val enText = en(text)
        assertTrue(enText.startsWith("Service returned 401: "))
        assertTrue(enText.contains("invalid api key"))
        assertNoChinese(enText)
    }

    @Test
    fun serverMessageUnknownCodeKeepsRawBody() {
        val text = AiFailureMessages.serverMessage(418, "teapot")
        assertEquals("服务返回 418：teapot", zh(text))
        assertEquals("Service returned 418: teapot", en(text))
    }

    @Test
    fun networkFailuresAreTypedAndLocalized() {
        val unknownHost = AiFailureMessages.describeNetworkFailure(UnknownHostException("no such host"))
        assertEquals("连不上服务器：域名解析失败，检查地址与网络", zh(unknownHost))
        assertNoChinese(en(unknownHost))

        val timeout = AiFailureMessages.describeNetworkFailure(SocketTimeoutException("read timed out"))
        assertEquals("连接超时：服务端没有响应", zh(timeout))
        assertNoChinese(en(timeout))

        val io = AiFailureMessages.describeNetworkFailure(IOException("connection reset"))
        assertEquals("网络中断：connection reset", zh(io))
        val ioEn = en(io)
        assertTrue(ioEn.contains("connection reset"))
        assertNoChinese(ioEn)
    }

    // ---- UiText 组合本身 ----

    @Test
    fun templateSubstitutesLiteralsAndNumbersSafely() {
        val text =
            UiText.Template(
                R.string.ai_err_http_with_hint_detail,
                UiText.Param.Number(400),
                UiText.Param.Nested(AiFailureMessages.str(R.string.ai_err_http_400_tools)),
                UiText.Param.Literal("100% raw %1\$s"),
            )
        assertEquals(
            "服务返回 400：这个模型可能不支持工具调用（已自动改用不带工具的请求再试）（原文：100% raw %1\$s）",
            zh(text),
        )
        val enText = en(text)
        assertTrue(enText.contains("400"))
        assertTrue(enText.contains("100% raw %1\$s"))
        assertNoChinese(enText)
    }

    @Test
    fun concatAndClampResolvePartsInOrder() {
        val text =
            UiText.Concat(
                UiText.DynamicString("key="),
                UiText.Template(R.string.ai_approval_long_value, UiText.Param.Number(1234)),
                UiText.Clamp(UiText.DynamicString("abcdefghij"), 4),
            )
        assertEquals("key=…（共 1234 字符）…abcd", zh(text))
        val enText = en(text)
        assertTrue("英文下应为英文模板，实际：$enText", enText.startsWith("key=…(1234 characters in total)…abcd"))
        assertNoChinese(enText)
    }

    // ---- 不可用原因：未配置 / 提供方尚未就绪 ----

    @Test
    fun unavailableReasonsFallBackToTypedResources() {
        // 注册表为空：如实报告「未注册任何 AI 提供方」
        val emptyRegistry = AiProviderRegistry()
        emptyRegistry.bindProfileRoute { null }
        val emptyReason = runBlocking { emptyRegistry.select().capabilities }.reason!!
        assertEquals("未注册任何 AI 提供方", zh(emptyReason))

        // 注册表按档案路由：active 为空且没有任何不可用提供方时 → 尚未配置 AI 服务
        val registry = AiProviderRegistry()
        registry.register(
            object : AiProvider {
                override val id: String = "stub"

                override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE)

                override suspend fun generate(
                    request: AiRequest,
                    toolsJson: String?,
                ): AiResult = AiResult.Success("ok", id)
            },
        )
        registry.bindProfileRoute { null }
        val caps = runBlocking { registry.select().capabilities }
        val reason = caps.reason!!
        assertEquals("尚未配置 AI 服务", zh(reason))
        assertEquals("No AI service configured yet", en(reason))
        assertTrue(reason is UiText.StringResource)
    }

    @Test
    fun remoteProviderMissingTargetGivesTypedReason() {
        // 没有注册 RemoteAiProvider，却把 active 指向一个普通远端档案 → AI 提供方尚未就绪
        val registry = AiProviderRegistry()
        registry.register(
            object : AiProvider {
                override val id: String = "other"

                override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.UNAVAILABLE, reason = UiText.DynamicString("other unavailable"))

                override suspend fun generate(
                    request: AiRequest,
                    toolsJson: String?,
                ): AiResult = AiResult.Success("x", id)
            },
        )
        registry.bindProfileRoute {
            AiProviderProfile(id = "p", name = "n", presetId = "custom", baseUrl = "https://x", currentModelId = "m")
        }
        val caps = runBlocking { registry.select().capabilities }
        val reason = caps.reason!!
        assertEquals("AI 提供方尚未就绪", zh(reason))
        assertEquals("The AI provider is not ready yet", en(reason))
    }
}
