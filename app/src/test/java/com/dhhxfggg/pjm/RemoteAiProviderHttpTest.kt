package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiFileUploader
import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.ai.RemoteAiProvider
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 真 HTTP/SSE 的契约测试（MockWebServer，不是打桩）。
 *
 * ### 为什么这组必须是真连接
 * 这一批修的三个缺陷都**只在真连接上才成立**：
 *  1. 服务端在 200 响应里塞错误体 —— 假提供方永远返回「成功」，测不到；
 *  2. 流中途断掉 —— 需要真的 TCP 连接被切断，`onFailure` 才会被调用；
 *  3. 上传被取消 —— 需要一条真的挂着的连接，才看得出「取消后多久返回」。
 *
 * 纯函数级的测试（`AiServerErrorBodyTest`）只能证明「判定逻辑对」，
 * 证明不了「这条路径真的走到那个判定」（#259 的教训：判定单测全绿、实际链路根本没调它）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteAiProviderHttpTest {
    private lateinit var context: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        // 取消类测试会留下一条挂着的连接，shutdown 等到超时会抛 —— 收掉就是
        runCatching { server.shutdown() }
    }

    /** 把一个指向假服务端的档案写进 store 并设为当前 —— 走的是生产的读取路径 */
    private suspend fun pointProviderAtServer(baseUrl: String = server.url("/v1").toString()) {
        val store = AiProviderStore(context)
        // 每次都从空表开始：DataStore 按 Context 缓存，会跨测试留下上一条档案
        store.saveAll(emptyList())
        store.setActiveId(null)
        store.add(
            AiProviderProfile(
                id = PROFILE_ID,
                name = "假服务端",
                presetId = "custom",
                baseUrl = baseUrl.trimEnd('/'),
                models = listOf(AiModelEntry(id = MODEL)),
                currentModelId = MODEL,
                enabled = true,
                // 关掉「文件直传」：上传是另一条路径，别让阶梯因为上传失败拐弯
                nativeFiles = false,
            ),
        )
        store.setActive(PROFILE_ID)
    }

    private fun provider(): RemoteAiProvider =
        RemoteAiProvider(
            context = context,
            providerStore = AiProviderStore(context),
            client =
                OkHttpClient
                    .Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .writeTimeout(5, TimeUnit.SECONDS)
                    .build(),
        )

    private fun ask(): AiResult =
        runBlocking {
            provider().generateStreaming(
                request = AiRequest(task = AiTask.QA, prompt = "你好"),
                onDelta = {},
                toolsJson = null,
            )
        }

    /**
     * 200 + `{"error":…}`：必须**吃到原文**并且让阶梯继续换请求形状重试。
     *
     * 这条同时覆盖两半：
     *  - 非流式那一档直接读响应体，认出 error；
     *  - 前面几档流式请求会收到「Content-Type 不是 event-stream」的失败，
     *    原来那被判成不可重试，于是整个阶梯在第一档就结束。
     */
    @Test
    fun errorBodyInsideHttp200IsReportedAndRetried() {
        // 每一档都给同样的 200+error，够整个阶梯用完
        repeat(8) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"error":{"message":"unsupported parameter: stream_options"}}"""),
            )
        }
        runBlocking { pointProviderAtServer() }

        val result = ask()

        assertTrue("必须是失败，实际：$result", result is AiResult.Failed)
        // 失败原因是可延迟本地化的 UiText：按中文界面解析后，服务端原文必须嵌在提示里。
        val failureText = (result as AiResult.Failed).message
        val shown =
            runCatching {
                val zhContext =
                    context.createConfigurationContext(
                        android.content.res
                            .Configuration(context.resources.configuration)
                            .apply { setLocale(java.util.Locale.SIMPLIFIED_CHINESE) },
                    )
                failureText.asString(zhContext)
            }.getOrElse { (failureText as? UiText.DynamicString)?.value.orEmpty() }
        assertTrue(
            "服务端的原文必须透出来，实际：$shown",
            shown.contains("unsupported parameter"),
        )
        assertTrue(
            "阶梯必须继续重试（原来第一档就返回，只有 1 次请求），实际 ${server.requestCount} 次",
            server.requestCount >= 2,
        )
    }

    /**
     * 流里一条 `data: {"error":…}`：这是**错误**，不是空回答。
     *
     * 原来它被当成「没有增量的 chunk」跳过，整轮最后只剩一句
     * 「服务返回了空内容」，而真正的拒绝理由（额度/字段）被丢掉，
     * 降级阶梯也不再降。
     *
     * 这里模拟一个真实网关：流式请求回 SSE 错误，非流式请求回正常答案。
     * 修好之后阶梯会退到非流式那一档并把答案拿回来（用户看到的是回答，
     * 而不是「服务返回了空内容」）。
     */
    @Test
    fun errorInsideEventStreamFallsBackToNonStreaming() {
        // 前几档是流式：回 SSE 错误（数量给足，阶梯的档位会按请求形状跳过几个）
        repeat(3) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"error\":{\"message\":\"quota exceeded for this key\"}}\n\n"),
            )
        }
        // 最后一档非流式：回正常答案
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"choices":[{"message":{"content":"退到非流式拿到的答案"}}],""" +
                        """"usage":{"prompt_tokens":3,"completion_tokens":4}}""",
                ),
        )
        runBlocking { pointProviderAtServer() }

        val result = ask()

        assertTrue("流里报错后必须退到非流式并成功，实际：$result", result is AiResult.Success)
        assertEquals("退到非流式拿到的答案", (result as AiResult.Success).text)
        assertTrue(
            "阶梯必须继续重试（原来第一档就返回「空内容」），实际 ${server.requestCount} 次",
            server.requestCount >= 2,
        )
    }

    /** 一条正常的流：两段正文 + [DONE] → 完整回答，且**不能**被标成截断 */
    @Test
    fun normalStreamIsCompleteAndNotTruncated() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"content\":\"，世界\"},\"finish_reason\":\"stop\"}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        runBlocking { pointProviderAtServer() }

        val result = ask()

        assertTrue("必须是成功，实际：$result", result is AiResult.Success)
        result as AiResult.Success
        assertEquals("你好，世界", result.text)
        assertTrue("正常的完整回答不能被标成截断", !result.truncated)
    }

    /**
     * 没有 `[DONE]`、也没有 `finish_reason` 的「干净关闭」：内容要留下，但必须标截断。
     *
     * 网关断流有两种收场：onFailure（连接被掐）与 onClosed（对方正常关闭了 HTTP 响应）。
     * 老实现只给 onFailure 标截断，onClosed 直接把已收到的半截当成完整回答落库。
     */
    @Test
    fun cleanCloseWithoutDoneOrFinishReasonIsTruncated() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"只说了半句\"}}]}\n\n"),
        )
        runBlocking { pointProviderAtServer() }

        val result = ask()

        assertTrue("必须是成功（内容已经收到），实际：$result", result is AiResult.Success)
        assertTrue(
            "没有 finish_reason 就关闭，必须标成截断，实际 truncated=${(result as AiResult.Success).truncated}",
            result.truncated,
        )
        assertEquals("只说了半句", result.text)
    }

    /** 网关先吐正文再发 [DONE]，但从未给 finish_reason：仍必须标成截断 */
    @Test
    fun doneWithoutFinishReasonIsTruncated() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"只说了半句\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        runBlocking { pointProviderAtServer() }

        val result = ask()

        assertTrue("必须成功，实际：$result", result is AiResult.Success)
        result as AiResult.Success
        assertEquals("只说了半句", result.text)
        assertTrue("没有 finish_reason 就 [DONE]，必须标成截断", result.truncated)
    }

    /** 干净关闭，但服务端给过 finish_reason：这是完整回答，不能误标截断 */
    @Test
    fun cleanCloseAfterFinishReasonIsComplete() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                // 只发一块，带 finish_reason，不发 [DONE] 就关闭
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"完整回答\"},\"finish_reason\":\"stop\"}]}\n\n"),
        )
        runBlocking { pointProviderAtServer() }

        val result = ask()

        assertTrue(result is AiResult.Success)
        result as AiResult.Success
        assertEquals("完整回答", result.text)
        assertTrue("给了 finish_reason 就是完整回答", !result.truncated)
    }

    /** finish_reason=length 表示服务端因长度上限截断，绝不能按完整回答落库。 */
    @Test
    fun finishReasonLengthIsMarkedTruncated() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"这是一段被长度上限截断的回答\"},\"finish_reason\":\"length\"}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        runBlocking { pointProviderAtServer() }

        val result = ask()

        assertTrue("内容必须保留，实际：$result", result is AiResult.Success)
        result as AiResult.Success
        assertEquals("这是一段被长度上限截断的回答", result.text)
        assertTrue("finish_reason=length 必须标成截断", result.truncated)
    }

    /** 流已吐出正文后再收到流内 error：不降级重试，不把两次尝试拼起来，按截断收尾。 */
    @Test
    fun errorAfterVisibleOutputIsTruncatedAndNotRetried() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"先发出来的一段\"}}]}\n\n" +
                        "data: {\"error\":{\"message\":\"upstream broke\"}}\n\n",
                ),
        )
        // 若实现错误地继续降级重试，这一档会返回第二段正文。
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"choices\":[{\"message\":{\"content\":\"第二次尝试\"}}]}"),
        )
        runBlocking { pointProviderAtServer() }
        val deltas = StringBuilder()
        val result =
            runBlocking {
                provider().generateStreaming(
                    request = AiRequest(task = AiTask.QA, prompt = "你好"),
                    onDelta = { deltas.append(it) },
                    toolsJson = null,
                )
            }

        assertTrue("已输出内容时按成功但截断收尾，实际：$result", result is AiResult.Success)
        result as AiResult.Success
        assertTrue("部分输出后收到 error 必须标成截断", result.truncated)
        assertEquals("先发出来的一段", result.text)
        assertEquals("界面增量不应出现第二次尝试", "先发出来的一段", deltas.toString())
        assertEquals("已发布增量后不得再降级重试", 1, server.requestCount)
    }

    /**
     * 流中途被掐断：已经收到的内容要留下，但必须标成**截断**。
     *
     * 原来这一支直接 `success()`，落库之后与「模型答完了」完全一样 ——
     * 历史里一条停在半句话的回答，用户和下一轮的模型都看不出来。
     */
    @Test
    fun brokenStreamKeepsPartialTextButIsMarkedTruncated() {
        // 先给两段正文，再在响应体中途断开
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"这是一段会\"}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"content\":\"被掐断的回\"}}]}\n\n",
                ).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                .setBodyDelay(50, TimeUnit.MILLISECONDS),
        )
        runBlocking { pointProviderAtServer() }

        val result = ask()

        // 连接被掐断有两种落点：已经收到内容（截断），或什么都没收到（失败）。
        // 这一条要守的是前者 —— 收到内容时必须标记。
        if (result is AiResult.Success) {
            assertTrue("收到内容后断流必须标成截断，实际 truncated=${result.truncated}", result.truncated)
            assertTrue("收到的那部分正文要留下", result.text.isNotEmpty())
        } else {
            assertTrue("没收到任何内容时只能是失败，实际：$result", result is AiResult.Failed)
        }
    }

    /** 用户按停止时，挂着的 SSE 请求必须被真正 cancel 掉，不能等满 readTimeout */
    @Test
    fun streamingCancellationReturnsPromptly() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"慢\"}}]}\n\n")
                    .setBodyDelay(10, TimeUnit.SECONDS),
            )
            pointProviderAtServer()

            val job =
                launch {
                    provider().generateStreaming(
                        request = AiRequest(task = AiTask.QA, prompt = "你好"),
                        onDelta = {},
                        toolsJson = null,
                    )
                }
            delay(300)
            val started = System.currentTimeMillis()
            job.cancelAndJoin()
            val elapsed = System.currentTimeMillis() - started

            assertTrue("取消后必须立刻返回，实际等了 ${elapsed}ms", elapsed < 3_000)
        }

    /**
     * 上传必须**可取消**。
     *
     * 原来用阻塞的 `execute()`：协程被取消后它仍卡在连接上，最长要等服务端
     * 150 秒（DeepSeek 的解析超时）。用户按「停止」后消息要卡满这么久才收场。
     * 这条用「响应头延迟 10 秒」制造一条挂着的连接，然后取消 ——
     * 用旧的 `execute()` 时 `cancelAndJoin()` 会等满 10 秒，断言必红。
     */
    @Test
    fun uploadReturnsPromptlyWhenCancelled() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE),
            )
            pointProviderAtServer(baseUrl = server.url("/v1").toString())
            val file = File(context.cacheDir, "cancel-me.pdf").apply { writeBytes(ByteArray(8 * 1024)) }
            val uploader = AiFileUploader(context)

            val job =
                launch {
                    runCatching {
                        uploader.upload(
                            baseUrl = server.url("/v1").toString().trimEnd('/'),
                            profileId = PROFILE_ID,
                            purpose = "user_data",
                            file = file,
                            mime = "application/pdf",
                        )
                    }
                }
            // 等请求真的发出去（服务端已收到），再取消
            val started = System.currentTimeMillis()
            while (server.requestCount == 0 && System.currentTimeMillis() - started < 3_000) {
                delay(20)
            }
            val cancelledAt = System.currentTimeMillis()
            job.cancelAndJoin()
            val elapsed = System.currentTimeMillis() - cancelledAt

            assertTrue("取消必须立刻返回（旧实现会卡满响应头延迟），实际等了 ${elapsed}ms", elapsed < 2_000)
        }

    /**
     * 降级到「不带工具」那一档时，历史里的工具段必须一起丢掉。
     *
     * 原来的阶梯只删 `tools` 字段、保留 `assistant.tool_calls` / `role=tool`：
     * DeepSeek 思考模式看到「有 tool_calls 却没有 reasoning_content」就回 400
     * 「reasoning_content 必须回传」，把第一档真正的拒绝原因整个盖住 ——
     * 用户看到的错误指向一个根本不存在的问题（实机截图里就是这样）。
     *
     * 这里用真 HTTP：第一档 400（字段不认），第二档正常流。断言第二档的请求体里
     * **没有** tool_calls / role=tool / reasoning_content / tools 四样中的任何一个。
     */
    @Test
    fun noToolsFallbackDropsToolProtocolFromHistory() {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"message":"max_tokens is not supported"}}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"降级后的回答\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )
        runBlocking { pointProviderAtServer() }

        val request =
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
                            reasoning = "先算一下",
                        ),
                        AiMessage(role = "assistant", content = "a", reasoning = "答完了"),
                    ),
            )

        val result =
            runBlocking {
                provider().generateStreaming(
                    request = request,
                    onDelta = {},
                    toolsJson = """[{"type":"function","function":{"name":"read_app_log"}}]""",
                )
            }

        assertTrue("第二档必须成功，实际：$result", result is AiResult.Success)
        assertEquals("降级后的回答", (result as AiResult.Success).text)
        assertEquals("应当恰好两次请求", 2, server.requestCount)

        val firstBody = server.takeRequest().body.readUtf8()
        assertTrue("第一档必须带 tools", firstBody.contains("\"tools\""))
        assertTrue("第一档必须有配对好的 tool_calls", firstBody.contains("\"tool_calls\""))

        val secondBody = server.takeRequest().body.readUtf8()
        assertTrue("第二档不能带 tools", !secondBody.contains("\"tools\""))
        assertTrue("第二档不能回放 tool_calls", !secondBody.contains("\"tool_calls\""))
        assertTrue("第二档不能有 role=tool", !secondBody.contains("\"role\":\"tool\""))
        assertTrue("第二档不能带非标准字段", !secondBody.contains("reasoning_content"))
        assertTrue("工具段要退化成一条说明", secondBody.contains("read_app_log"))
    }

    private companion object {
        const val PROFILE_ID = "http-test-profile"
        const val MODEL = "test-model"
    }
}
