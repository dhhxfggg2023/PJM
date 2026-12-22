package com.dhhxfggg.pjm

import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 插件流式聊天把 tool_delta（Anthropic 的 input_json_delta）拼回工具参数的守卫。
 *
 * 真实事故：插件把 content_block_start 的占位 {} 与后续分片一起拼进 arguments，
 * 宿主只补空白 arguments，于是最终值成了 {}{"limit":50}，所有工具调用都在 JSON 解析处失败。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PjmPluginChatDeltaTest {
    private fun provider(
        events: List<String>,
        reply: String,
    ): PjmPluginProvider {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val manifest =
            PjmPluginManifest(
                id = "plugin.chat",
                name = "Chat",
                description = "test",
                version = "1",
                entryClass = "pjm.plugin.Entry",
                dexFiles = listOf("classes.dex"),
                allowHosts = listOf("127.0.0.1"),
                capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
            )
        val host = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(context))
        val fake =
            object : PjmPlugin {
                override fun call(
                    method: String,
                    argsJson: String,
                ): String {
                    events.forEach { host.emit(it) }
                    return reply
                }
            }
        val profile =
            AiProviderProfile(
                id = "p1",
                name = "Chat",
                presetId = "plugin:plugin.chat",
                baseUrl = "",
                models = emptyList(),
                currentModelId = "m1",
            )
        return PjmPluginProvider("plugin.chat", "Chat", fake, host) { profile }
    }

    private fun request() = AiRequest(task = AiTask.QA, prompt = "sys", inputText = "hi")

    @Test
    fun streamedDeltasWinOverThePlaceholderArguments() =
        runBlocking {
            val delta =
                "{\"type\":\"tool_delta\",\"id\":\"call_1\",\"argumentsDelta\":\"{\\\"limit\\\":50}\"}"
            // start 帧的占位 {} 被错误拼进 arguments：最终字段带损坏前缀，而事件流才是干净参数
            val reply = """{"ok":true,"text":"","toolCalls":[{"id":"call_1","name":"list_cabinet","arguments":"{}{\"limit\":50}"}]}"""
            val provider = provider(listOf(delta), reply)
            val result = provider.generateStreaming(request(), {}, null)
            assertTrue(result is AiResult.Success)
            val call = (result as AiResult.Success).toolCalls.single()
            assertEquals("call_1", call.id)
            assertEquals("""{"limit":50}""", call.arguments)
        }

    @Test
    fun blankFinalArgumentsAreFilledFromStream() =
        runBlocking {
            val deltas =
                listOf(
                    "{\"type\":\"tool_delta\",\"id\":\"call_2\",\"argumentsDelta\":\"{\\\"lines\\\":80}\"}",
                )
            val reply = """{"ok":true,"text":"","toolCalls":[{"id":"call_2","name":"read_app_log","arguments":"{}"}]}"""
            val provider = provider(deltas, reply)
            val result = provider.generateStreaming(request(), {}, null)
            val call = (result as AiResult.Success).toolCalls.single()
            assertEquals("""{"lines":80}""", call.arguments)
        }

    @Test
    fun finalArgumentsStillWorkWithoutAnyStreamEvents() =
        runBlocking {
            val reply = """{"ok":true,"text":"","toolCalls":[{"id":"call_3","name":"list_app_actions","arguments":"{}"}]}"""
            val provider = provider(emptyList(), reply)
            val result = provider.generateStreaming(request(), {}, null)
            val call = (result as AiResult.Success).toolCalls.single()
            assertEquals("{}", call.arguments)
        }

    @Test
    fun blankArgumentsWithNoDeltasBecomeEmptyObject() =
        runBlocking {
            val reply = """{"ok":true,"text":"","toolCalls":[{"id":"call_4","name":"list_app_actions","arguments":""}]}"""
            val provider = provider(emptyList(), reply)
            val result = provider.generateStreaming(request(), {}, null)
            val call = (result as AiResult.Success).toolCalls.single()
            assertEquals("{}", call.arguments)
        }
}
