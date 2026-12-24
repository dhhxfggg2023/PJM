package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.callAwait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 *
 * 协议是「用户填的 base_url + /chat/completions」，**绝不自动补 /v1**：
 * 但要先 trimEnd 斜杠 —— 智谱官方示例的 base_url 带尾斜杠，
 *
 * Ollama 官方明说「客户端要求填 API key，但 Ollama 会忽略它」，
 *
 * SSE 的 tool_calls 会被拆成多帧：工具名与参数分多次到达，按 index 排列。
 * 累加结果放在 [pendingToolCalls]，由调用方在拿到结果之后读取。
 */
internal fun remoteStreamHardCap(): Int = RemoteStreamLimits.MAX_STREAM_CHARS

internal fun remoteToolArgumentsHardCap(): Int = RemoteStreamLimits.MAX_TOOL_ARGUMENTS_CHARS

class RemoteAiProvider(
    private val context: Context,
    private val providerStore: AiProviderStore,
    private val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            // 超长推理可能超过 2 分钟：120s 会掐断连接；事件驱动 SSE 靠主动 close 收尾，放宽安全。
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build(),
) : AiProvider {
    override val id: String = ID

    /**
     *
     * 「现在用哪个服务、哪个模型、哪个 Key」只有 [AiProviderStore] 知道。
     * 而不一致的表现是「设置页显示 A，聊天时用的却是 B」。
     */
    private suspend fun resolveConfig(): ResolvedConfig {
        val profile =
            providerStore.loadActive()
                ?: return ResolvedConfig(baseUrl = "", model = "", apiKey = "", hasApiKey = false)
        return ResolvedConfig(
            baseUrl = profile.baseUrl,
            model = profile.currentModelName,
            apiKey = AiCredentialStore.loadForProfile(context, profile.id),
            hasApiKey = AiCredentialStore.hasKeyForProfile(context, profile.id),
            reasoningEffort = profile.currentModel?.reasoningEffort,
        )
    }

    /** 解析后的服务配置 */
    private data class ResolvedConfig(
        val baseUrl: String,
        val model: String,
        val apiKey: String,
        val hasApiKey: Boolean,
        val reasoningEffort: AiReasoningEffort? = null,
    )

    override suspend fun capabilities(): AiCapabilities {
        val config = resolveConfig()
        if (config.baseUrl.isBlank()) {
            return AiCapabilities(
                availability = AiAvailability.UNAVAILABLE,
                reason = AiFailureMessages.str(R.string.ai_err_no_base_url),
            )
        }
        if (config.model.isBlank()) {
            return AiCapabilities(
                availability = AiAvailability.UNAVAILABLE,
                reason = AiFailureMessages.str(R.string.ai_err_no_model),
            )
        }
        // 密钥库不可用且用户填了 key：明确报不可用，
        // 而不是悄悄把 key 丢掉后发一个必然 401 的请求。
        if (!AiCredentialStore.isAvailable && config.hasApiKey) {
            return AiCapabilities(
                availability = AiAvailability.UNAVAILABLE,
                reason = AiFailureMessages.str(R.string.ai_err_keystore_unavailable),
            )
        }
        return AiCapabilities(
            availability = AiAvailability.REMOTE,
            providerId = ID,
        )
    }

    override suspend fun generate(
        request: AiRequest,
        toolsJson: String?,
    ): AiResult =
        withContext(Dispatchers.IO) {
            val config = resolveConfig()
            if (config.baseUrl.isBlank() || config.model.isBlank()) {
                return@withContext AiResult.Unavailable(AiFailureMessages.str(R.string.ai_err_not_configured))
            }
            // 与流式共用同一条降级梯度（见 [STREAM_VARIANTS] 与 generateStreaming 的注释）：
            // 两条路径各自写一套请求装配，迟早出现「流式能用、非流式报错」这种
            // 只在某一种模式下复现的问题。这里只把 `stream` 强制关掉，其余完全一致。
            var last: AiResult = AiResult.Failed(AiFailureMessages.str(R.string.ai_err_request_not_sent))
            var lastRejected = false
            // 服务端已经明确拒绝思考强度：后面带它的档位一律跳过
            var skipReasoning = false
            RemoteRequestVariants.STREAM.forEachIndexed { index, variant ->
                val redundant =
                    index > 0 &&
                        !variant.withTools &&
                        toolsJson.isNullOrBlank() &&
                        RemoteRequestVariants.STREAM[index - 1].withTools
                if (redundant) return@forEachIndexed
                // 已经被明确拒绝的字段不再重复发送（见 [Attempt.rejectDetail]）
                if (shouldSkipVariant(variant.withReasoning, skipReasoning)) return@forEachIndexed
                val body =
                    buildRequestBody(
                        model = config.model,
                        request = request,
                        // 非流式入口永远不发 stream=true
                        stream = false,
                        toolsJson = if (variant.withTools) toolsJson else null,
                        reasoningEffort = if (variant.withReasoning) config.reasoningEffort else null,
                        includeUsage = false,
                        withMaxTokens = variant.withMaxTokens,
                    )
                val attempt = callOnce(config, body, stream = false) {}
                last = attempt.result
                lastRejected = attempt.rejected
                if (isReasoningRejection(attempt.rejectDetail)) skipReasoning = true
                if (last is AiResult.Success) return@withContext last
                if (!attempt.rejected) return@withContext last
                PjmLogger.w(TAG, "请求被服务端拒绝（${attempt.status}），降级重试：${variant.label} → 下一档")
            }
            retryWithoutVision(config, request, {}, last, lastRejected)
        }

    /**
     *
     * 混在一起会让「关掉流式」变成运行时分支而不是两个明确入口。
     * ### 请求被拒时逐级降级
     * 有的网关收到不认识的 `stream_options` 直接 400；有的模型不支持 `tools`，
     * `max_completion_tokens` 而不是 `max_tokens`。
     * 把最完整的那一版请求**只发一次**行不通：任何一个字段不被接受就是一次失败 ——
     * 所以按「能力从全到简」依次尝试，**只有 4xx（请求被拒）才降级**；
     *
     * 输出上限），`messages` 与 system prompt 一个字节都不动。
     */
    override suspend fun generateStreaming(
        request: AiRequest,
        onDelta: (String) -> Unit,
        toolsJson: String?,
    ): AiResult =
        withContext(Dispatchers.IO) {
            val config = resolveConfig()
            if (config.baseUrl.isBlank() || config.model.isBlank()) {
                return@withContext AiResult.Unavailable(AiFailureMessages.str(R.string.ai_err_not_configured))
            }
            var last: AiResult = AiResult.Failed(AiFailureMessages.str(R.string.ai_err_request_not_sent))
            var lastRejected = false
            // 服务端已经明确拒绝思考强度：后面带它的档位一律跳过
            var skipReasoning = false
            RemoteRequestVariants.STREAM.forEachIndexed { index, variant ->
                // 「去掉工具」这一档在没有工具清单时与上一档完全一样，跳过免得白跑
                val redundant =
                    index > 0 &&
                        !variant.withTools &&
                        toolsJson.isNullOrBlank() &&
                        RemoteRequestVariants.STREAM[index - 1].withTools
                if (redundant) return@forEachIndexed
                // 已经被明确拒绝的字段不再重复发送（见 [Attempt.rejectDetail]）
                if (shouldSkipVariant(variant.withReasoning, skipReasoning)) return@forEachIndexed
                val body =
                    buildRequestBody(
                        model = config.model,
                        request = request,
                        stream = variant.stream,
                        toolsJson = if (variant.withTools) toolsJson else null,
                        reasoningEffort = if (variant.withReasoning) config.reasoningEffort else null,
                        includeUsage = variant.withStreamOptions,
                        withMaxTokens = variant.withMaxTokens,
                    )
                val attempt = callOnce(config, body, variant.stream, onDelta)
                last = attempt.result
                lastRejected = attempt.rejected
                if (isReasoningRejection(attempt.rejectDetail)) skipReasoning = true
                if (last is AiResult.Success) return@withContext last
                if (!attempt.rejected) return@withContext last
                PjmLogger.w(TAG, "请求被服务端拒绝（${attempt.status}），降级重试：${variant.label} → 下一档")
            }
            retryWithoutVision(config, request, onDelta, last, lastRejected)
        }

    /**
     * 去掉图片用最保守的非流式请求再试一次，让模型基于文字回答并如实说明看不到图。
     * ### 为什么只处理 4xx
     * 不能把它误判成「模型不支持看图」。那些错误原样返回给用户。
     */
    private suspend fun retryWithoutVision(
        config: ResolvedConfig,
        request: AiRequest,
        onDelta: (String) -> Unit,
        last: AiResult,
        lastRejected: Boolean,
    ): AiResult {
        if (!shouldRetryWithoutVision(last, lastRejected, request)) return last
        val stripped = request.withoutImages(VISION_UNAVAILABLE_NOTICE)
        val body =
            buildRequestBody(
                model = config.model,
                request = stripped,
                stream = false,
                toolsJson = null,
                reasoningEffort = null,
                includeUsage = false,
                withMaxTokens = false,
            )
        val attempt = callOnce(config, body, stream = false, onDelta = {})
        return when (attempt.result) {
            is AiResult.Success -> attempt.result
            else -> last // 无图重试也失败：保留原来那条更具体的错误
        }
    }

    /**
     *
     *   网络错误、超时、5xx 都不算 —— 换个请求体也救不回来。
     */
    private data class Attempt(
        val result: AiResult,
        val rejected: Boolean = false,
        val status: Int = 0,
        /**
         *
         * 后面每一档只要还带着思考强度就必然同样被拒 —— 白撞两三次 400，
         * 表现为「时不时提示不支持思考强度」。
         */
        val rejectDetail: String = "",
    )

    /** 一次 HTTP 调用：流式走 SSE，非流式一次性读响应体 */
    private suspend fun callOnce(
        config: ResolvedConfig,
        body: String,
        stream: Boolean,
        onDelta: (String) -> Unit,
    ): Attempt {
        val apiKey = config.apiKey
        val endpoint = config.baseUrl.trimEnd('/') + "/chat/completions"
        // 建请求会在地址非法时抛（用户手打错、输入法转全角）。
        // 流式路径没有 try 兜着它 —— 一次错地址就是一次崩溃。
        val httpRequest =
            runCatching {
                Request
                    .Builder()
                    .url(endpoint)
                    .header("Content-Type", "application/json")
                    .apply {
                        if (stream) header("Accept", "text/event-stream")
                        if (apiKey.isNotEmpty()) header("Authorization", "Bearer " + apiKey)
                    }.post(body.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
            }.getOrElse {
                PjmLogger.e(TAG, "服务地址非法，无法发起请求", it)
                return Attempt(
                    AiResult.Failed(
                        message = AiFailureMessages.template(R.string.ai_err_invalid_base_url, AiFailureMessages.lit(it.message ?: "")),
                        cause = it,
                    ),
                )
            }
        return if (stream) streamOnce(httpRequest, onDelta) else nonStreamOnce(httpRequest)
    }

    /**
     *
     * 协程取消本身是 [CancellationException]，它必须**原样抛出** ——
     */
    private suspend fun nonStreamOnce(httpRequest: Request): Attempt =
        try {
            client.callAwait(httpRequest).use { response ->
                if (!response.isSuccessful) {
                    val detail = runCatching { response.body?.string()?.take(300) }.getOrNull().orEmpty()
                    // 4xx 原文必须进日志：界面上只显示前 3 行（可展开），
                    // 而排查「到底哪个字段不对」只看得到摘要是不够的。
                    // 实机教训：一条 400 被我们自己的 hint 说成「不支持思考强度」，
                    // 真因（reasoning_content 没回传）只有原文里写着。
                    PjmLogger.w(TAG, "服务端 ${response.code} 原文: $detail")
                    Attempt(
                        result = AiResult.Failed(message = RemoteAiErrorMessages.serverMessage(response.code, detail)),
                        rejected = response.code in 400..499,
                        status = response.code,
                        rejectDetail = detail,
                    )
                } else {
                    val raw = response.body?.string().orEmpty()
                    // 200 里塞错误体：不是「空内容」，是服务端明确拒绝了这次请求。
                    // 判成空内容的话，用户只看到「服务返回了空内容」，
                    // 而且降级阶梯会停在第一档（见 serverErrorOf）。
                    val serverError = serverErrorInBody(raw)
                    if (serverError != null) {
                        PjmLogger.w(TAG, "服务端 200 但返回错误体: $serverError")
                        Attempt(
                            result = AiResult.Failed(message = AiFailureMessages.template(R.string.ai_err_server_error_in_body, AiFailureMessages.lit(serverError))),
                            // 让阶梯继续换形状重试：这类网关往往只在某个字段上翻脸
                            rejected = true,
                            rejectDetail = raw.take(300),
                        )
                    } else {
                        val calls = RemoteAiResponseParser.parseToolCalls(raw)
                        val text = RemoteAiResponseParser.parseNonStreaming(raw)
                        // 有工具提议时正文可能是空的：那是「模型要先查再答」，不是空响应。
                        if (calls.isEmpty() && text.isBlank()) {
                            Attempt(AiResult.Failed(AiFailureMessages.str(R.string.ai_err_empty_response)))
                        } else {
                            val usage =
                                runCatching {
                                    RemoteAiResponseParser.parseUsage(Json.parseToJsonElement(raw).jsonObject["usage"] as? JsonObject)
                                }.getOrDefault(AiTokenUsage.NONE)
                            Attempt(AiResult.Success(text, ID, toolCalls = calls, usage = usage))
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            // 取消不是失败：原样抛出，让调用方（含上层的 withContext）看到取消本身。
            throw e
        } catch (e: Exception) {
            PjmLogger.e(TAG, "AI 调用失败", e)
            Attempt(AiResult.Failed(message = RemoteAiErrorMessages.describeNetworkFailure(e), cause = e))
        }

    /**
     *
     * 「换个请求形状再试有没有意义」。SSE 的 `onOpen` 拿到的是**响应头**，
     */
    private suspend fun streamOnce(
        httpRequest: Request,
        onDelta: (String) -> Unit,
    ): Attempt {
        val collected = StringBuilder()
        // 推理过程单独累加：它是模型的内部草稿，
        // **不该**原样回喂给模型，也不该混进正文。
        val reasoning = StringBuilder()
        // 工具调用分片按 index 累加；用并发 map 是因为 SSE 回调在读写器线程上。
        val builders = ConcurrentHashMap<Int, RemoteAiResponseParser.ToolCallBuilder>()
        // token 用量。只能是**一个** chunk 带（流末尾那个），
        // 但用可变量接住比「读到了就存」简单，且能容忍个别网关多分发一次。
        val usage = AtomicReference(AiTokenUsage.NONE)
        // 服务端拒绝时的状态码与正文，由 onOpen/onFailure 填，供降级判断使用
        val rejectStatus = AtomicInteger(0)
        val rejectDetail = AtomicReference("")
        // 「200 里带错误体」这一类拒绝没有状态码可看：流里一条 error、或者 2xx 但
        // Content-Type 不是 event-stream。用这个标志把它们并进 `rejected`，
        // 否则阶梯会在第一档就返回（见 serverErrorOf 的注释）。
        val rejectedByBody = AtomicBoolean(false)
        // 是否见过服务端给的 finish_reason。
        //
        // 流「正常关闭」有两种完全不同的含义：说完了（带 finish_reason）与
        // 被网关提前掐断（没说完）。只按「有没有内容」判定的话，第二种会被
        // 落库成完整回答 —— 历史里一条停在半句话的回答看起来与正常回答一模一样。
        val finishReason = AtomicReference<String?>(null)
        var malformedCount = 0
        val activeSource = AtomicReference<EventSource?>(null)
        val cancelledByLimit = AtomicBoolean(false)
        val streamDeadlineMs = System.currentTimeMillis() + RemoteStreamLimits.MAX_STREAM_DURATION_MS

        // 整轮结束才发布工具提议：半帧的参数不能拿去执行。
        // 工具提议随 [AiResult.Success] 一起返回 —— 不再挂在 Provider 的可变状态上
        // （那是并发会话互相踩的来源）。
        fun finishCalls(): List<AiToolCall> =
            builders.entries
                .sortedBy { it.key }
                .map { it.value.toCall() }
                .filter { it.name.isNotEmpty() }

        fun success(): AiResult.Success =
            AiResult.Success(
                collected.toString(),
                ID,
                toolCalls = finishCalls(),
                reasoning = reasoning.takeIf { it.isNotEmpty() }?.toString(),
                usage = usage.get(),
            )

        // 这一轮是否拿到了可用内容：正文、推理、工具提议**任一**非空就算。
        // 只有工具提议、没有正文是合法的（模型要先查再答），不能判成空响应。
        fun hasContent(): Boolean = collected.isNotEmpty() || reasoning.isNotEmpty() || finishCalls().isNotEmpty()

        /**
         *
         * 全空时**不能**交 [AiResult.Success]：正文是空串的成功结果在上层看来和
         *
         *   （HTTP 状态码、网络异常）就传进来，免得统一文案盖掉真正的线索。
         */
        fun finishResult(emptyFailure: AiResult = AiResult.Failed(AiFailureMessages.str(R.string.ai_err_empty_response))): AiResult = if (hasContent()) success() else emptyFailure

        /**
         * length / content_filter / 未知值都意味着输出不完整，不能按正常完成落库。
         * 工具调用只有在 finish_reason 为 tool_calls（或网关省略原因但已给出完整工具提议）时可用；
         * length 截断在工具参数中间时绝不能把半截参数交给执行器。
         */
        fun streamCompleteResult(): AiResult {
            if (!hasContent()) return finishResult()
            val reason = finishReason.get()?.lowercase()
            val complete =
                when (reason) {
                    null, "" -> false
                    "stop", "end_turn" -> true
                    "tool_calls", "function_call", "tool_use" -> finishCalls().isNotEmpty()
                    else -> false
                }
            return if (complete) success() else success().copy(truncated = true)
        }

        // 当前这条 SSE 连接。收到 `[DONE]` 后要主动 cancel()：服务端发完 `[DONE]`
        // 未必立刻断开，不关就一直挂到 readTimeout；服务端之后再推事件，
        // 还会往一个已经结束的会话里追加内容。

        val outcome =
            suspendCancellableCoroutine { continuation ->
                // 一条流只会结束一次。okhttp-sse 的四个回调并不互斥：
                // 服务端发完 [DONE] 后正常关闭连接，onEvent 与 onClosed 会先后到达。
                // 用 CAS 把「检查 + 占用恢复权」合成一个原子操作，后到的回调直接返回。
                // 不能用 isActive + resume：两个线程可能同时看到 isActive == true，
                // 后到的 resume 会抛 Already resumed。
                val resumeGate = AtomicBoolean(false)

                fun resumeOnce(result: AiResult) {
                    if (!resumeGate.compareAndSet(false, true)) return
                    continuation.resume(result)
                }
                val listener =
                    object : EventSourceListener() {
                        override fun onOpen(
                            eventSource: EventSource,
                            response: Response,
                        ) {
                            if (!response.isSuccessful) {
                                // 把服务端原文读出来：`服务返回 400` 这一句本身
                                // 对用户没有任何可操作性，得让 RemoteAiErrorMessages 翻译。
                                val detail =
                                    runCatching { response.body?.string()?.take(300) }
                                        .getOrNull()
                                        .orEmpty()
                                rejectStatus.set(response.code)
                                rejectDetail.set(detail)
                                resumeOnce(
                                    AiResult.Failed(message = RemoteAiErrorMessages.serverMessage(response.code, detail)),
                                )
                            }
                        }

                        override fun onEvent(
                            eventSource: EventSource,
                            id: String?,
                            type: String?,
                            data: String,
                        ) {
                            // [DONE] 表示流结束
                            if (data.trim() == DONE_MARKER) {
                                // [DONE] 只是传输结束，不等于模型给出了 finish_reason。
                                // 中转网关先吐正文再发 [DONE] 时，已收到的内容可能是半截；
                                // 与 onClosed/onFailure 使用同一条截断判定。
                                val result = streamCompleteResult()
                                resumeOnce(result)
                                // 恢复之后再主动关连接：服务端发完 [DONE] 未必立刻断开，
                                // 不关就一直挂到 readTimeout，之后推的事件还会落到已结束的会话上。
                                // cancel() 会回调 onFailure，但 resumeOnce 的 CAS 已经占住恢复权，
                                // 已经恢复的协程不会被第二次恢复。
                                activeSource.get()?.cancel()
                                return
                            }
                            val chunk = RemoteAiResponseParser.parseChunk(data)
                            if (chunk.malformed) {
                                malformedCount++
                                PjmLogger.w(TAG, "跳过损坏的 SSE 分片（第 $malformedCount 次）：${chunk.malformedDetail}")
                                if (malformedCount >= RemoteStreamLimits.MAX_MALFORMED_CHUNKS && collected.isEmpty() && reasoning.isEmpty()) {
                                    rejectedByBody.set(true)
                                    resumeOnce(AiResult.Failed(message = AiFailureMessages.raw("模型服务连续返回无法解析的数据块，已中止本次流式请求")))
                                    activeSource.get()?.cancel()
                                }
                                return
                            }
                            if (System.currentTimeMillis() > streamDeadlineMs) {
                                cancelledByLimit.set(true)
                                PjmLogger.w(TAG, "流式请求超过整轮时长上限，已主动结束")
                                resumeOnce(streamCompleteResult())
                                activeSource.get()?.cancel()
                                return
                            }
                            // 服务端在 200 的流里塞了一条错误（`data: {"error":…}`）：
                            // 它不是回答，必须按「请求被拒」收场 —— 一是把真正的理由
                            // 交给用户，二是让降级阶梯继续换请求形状重试。
                            // 当成空块跳过的话，整轮只剩「服务返回了空内容」。
                            if (chunk.error != null) {
                                // 已经向界面发布过增量：这不是「请求尚未开始就被拒」，
                                // 不能再降级重试，否则下一档会从头输出，把两次尝试拼在一起。
                                if (collected.isNotEmpty() || reasoning.isNotEmpty()) {
                                    PjmLogger.w(TAG, "流已输出部分内容后收到错误体，按截断收尾：${chunk.error}")
                                    resumeOnce(success().copy(truncated = true))
                                    activeSource.get()?.cancel()
                                    return
                                }
                                rejectedByBody.set(true)
                                rejectDetail.set(chunk.error)
                                PjmLogger.w(TAG, "流里返回错误体: ${chunk.error}")
                                resumeOnce(
                                    AiResult.Failed(message = AiFailureMessages.template(R.string.ai_err_server_error_in_stream, AiFailureMessages.lit(chunk.error))),
                                )
                                activeSource.get()?.cancel()
                                return
                            }
                            // 用量必须**先**收下：带用量的 chunk 没有 choices，
                            // 也不会有正文/工具分片，走到下面任何一支都不会再处理它。
                            if (chunk.finishReason != null) finishReason.set(chunk.finishReason)
                            if (chunk.usage.hasData) usage.set(chunk.usage)
                            if (chunk.content.isNotEmpty() && RemoteStreamLimits.appendBounded(collected, chunk.content, onDelta)) {
                                cancelledByLimit.set(true)
                                PjmLogger.w(TAG, "流式正文超过字符硬上限，已截断收尾")
                                resumeOnce(success().copy(truncated = true))
                                activeSource.get()?.cancel()
                                return
                            }
                            if (chunk.reasoning.isNotEmpty()) RemoteStreamLimits.appendBounded(reasoning, chunk.reasoning) {}
                            chunk.toolCalls.forEach { piece ->
                                if (builders.size >= RemoteStreamLimits.MAX_TOOL_CALLS_PER_STREAM && !builders.containsKey(piece.index)) return@forEach
                                val builder = builders.computeIfAbsent(piece.index) { RemoteAiResponseParser.ToolCallBuilder() }
                                if (piece.id.isNotEmpty()) builder.id = piece.id.take(256)
                                if (piece.name.isNotEmpty()) builder.name = piece.name.take(256)
                                if (RemoteStreamLimits.appendToolArgs(builder.arguments, piece.argumentsDelta)) cancelledByLimit.set(true)
                            }
                            if (cancelledByLimit.get() && finishCalls().isNotEmpty()) {
                                resumeOnce(AiResult.Success(collected.toString(), ID, reasoning = reasoning.takeIf { it.isNotEmpty() }?.toString(), usage = usage.get(), truncated = true))
                                activeSource.get()?.cancel()
                            }
                        }

                        override fun onClosed(eventSource: EventSource) {
                            // 服务没发 [DONE] 就断开：已收到的内容仍然算结果，全空则按空响应处理。
                            // 但如果连 finish_reason 都没见过，这条流只是「被干净地掐断」——
                            // 内容必须标成截断，不能伪装成完整回答（见 sawFinishReason）。
                            val result = streamCompleteResult()
                            resumeOnce(result)
                        }

                        override fun onFailure(
                            eventSource: EventSource,
                            t: Throwable?,
                            response: Response?,
                        ) {
                            // 已经吐过内容：这次错误只是收尾，已收到的一律照常算结果。
                            // ### 但它是**被截断**的一半
                            // 流在中途断掉与「模型答完了」在内容上长得一样，
                            // 不分出来的话历史里会留下一条看着正常、其实停在半句话的回答
                            // （见 AiResult.Success.truncated）。
                            if (hasContent()) {
                                resumeOnce(success().copy(truncated = true))
                                return
                            }
                            // 有响应体就说明是 HTTP 层的拒绝（可能是 4xx），
                            // 而不是网络断了 —— 这一支同样要参与降级判断。
                            val code = response?.code ?: 0
                            val detail =
                                runCatching { response?.body?.string()?.take(300) }
                                    .getOrNull()
                                    .orEmpty()
                            if (code > 0) {
                                PjmLogger.w(TAG, "流式请求被拒 $code 原文: $detail")
                                rejectStatus.set(code)
                                rejectDetail.set(detail)
                            }
                            // 2xx 但流式解析失败：最常见的原因是网关没理会 `stream: true`，
                            // 直接回了一份普通 JSON（Content-Type 不是 event-stream）。
                            // 这种失败换个更简单的请求形状就有救（最后一档就是非流式），
                            // 必须让阶梯继续降级 —— 否则「中转站能用非流式、不能流式」
                            // 会表现成一直报错，而错误信息完全指不到这一层。
                            //
                            // 判据看**响应头**而不是异常：okhttp-sse 在「2xx 但不是事件流」
                            // 时传进来的 `t` 是 null（实测，见 RemoteAiProviderHttpTest），
                            // 只认异常文案会漏掉整整一类网关。
                            if (code in 200..299 && (response?.isEventStream() != true || isInvalidEventStream(t))) {
                                rejectedByBody.set(true)
                            }
                            val failure =
                                AiResult.Failed(
                                    message =
                                        when {
                                            code > 0 -> RemoteAiErrorMessages.serverMessage(code, detail)
                                            t is Exception -> RemoteAiErrorMessages.describeNetworkFailure(t)
                                            else -> t?.message?.let { AiFailureMessages.raw(it) } ?: AiFailureMessages.str(R.string.ai_err_connect_failed)
                                        },
                                    cause = t,
                                )
                            // 走到这里三者必然全空，交给统一判定保留上面更具体的原因。
                            resumeOnce(finishResult(failure))
                        }
                    }
                val factory = EventSources.createFactory(client)
                val eventSource = factory.newEventSource(httpRequest, listener)
                activeSource.set(eventSource)
                continuation.invokeOnCancellation { eventSource.cancel() }
                if (resumeGate.get()) eventSource.cancel()
            }
        val status = rejectStatus.get()
        return Attempt(
            result = outcome,
            // 只有「服务端明确拒绝了这个请求」才值得换形状重试：4xx，或者 200 里带错误体
            // （见 rejectedByBody）。5xx 与网络错误换什么形状都一样。
            rejected = outcome is AiResult.Failed && (status in 400..499 || rejectedByBody.get()),
            status = status,
            rejectDetail = rejectDetail.get(),
        )
    }

    /**
     * 拼请求体；[stream] 为 true 时要求服务端按 SSE 分块返回。
     *
     * [toolsJson] 非空时带上工具清单 —— 这是模型能调工具的前提。
     *
     * ### `reasoning_effort` 只在**明确设了**才发
     * 没设就不写这个字段。理由：不少模型（尤其是本机小模型、
     * 以及不支持思考的厂商）收到这个字段会直接 400。
     * 「默认不发送」等于「用服务端的默认值」，这是最安全的行为。
     * 字段位置选**顶层**而不是 `extra_body`：OpenAI 官方与
     * LM Studio / Ollama 的兼容层都认顶层；本项目只对 OpenAI 兼容协议，
     * 没有包一层 `extra_body` 的必要。
     */
    private fun buildRequestBody(
        model: String,
        request: AiRequest,
        stream: Boolean = false,
        toolsJson: String? = null,
        reasoningEffort: AiReasoningEffort? = null,
        includeUsage: Boolean = true,
        withMaxTokens: Boolean = true,
    ): String {
        val payload =
            buildJsonObject {
                put("model", JsonPrimitive(model))
                // 带工具时才回填 reasoning_content（DeepSeek 思考模式的硬要求）。
                // 不带工具时**连工具协议一起降级**：assistant.tool_calls / role=tool
                // 本来就没有意义（这一档正是因为模型/网关不收 tools 才走到），
                // 而只删 tools 字段、保留 tool_calls 会造出一个自相矛盾的请求 ——
                // DeepSeek 思考模式会回 400「reasoning_content 必须回传」，
                // 于是真正的首错被这一层假错盖住（见 buildMessages 的 flushTools）。
                val toolProtocol = !toolsJson.isNullOrBlank()
                put(
                    "messages",
                    buildMessages(
                        request = request,
                        echoReasoning = toolProtocol,
                        replayToolCalls = toolProtocol,
                    ),
                )
                // ### `max_tokens` 的下限
                //
                // 推理模型的思考过程与正文**共用**这一个额度：额度给少了，
                // 模型会把它全花在思考上，正文一个字都没来得及输出，
                // 响应里 content 是空串。而空正文被判定成「服务返回了空内容」——
                // 用户看到的就是「一直报错」，且错误信息完全指不到真正的原因。
                //
                // 所以给一个 4096 token 的下限：普通对话用不到这么多（不会多花钱，
                // 服务端按实际生成长度计费），推理模型则有余量把话说完。
                //
                // 降级到最后一档时干脆**不发**这个字段，让服务端用自己的默认上限 ——
                // 这比发一个它可能不认的字段更稳。
                if (withMaxTokens) {
                    put("max_tokens", JsonPrimitive((request.maxOutputChars / 4).coerceAtLeast(MIN_MAX_TOKENS)))
                }
                if (stream) {
                    put("stream", JsonPrimitive(true))
                    // 让服务端在**最后一个 chunk** 里带回 token 用量。
                    //
                    // OpenAI 兼容协议下，流式响应默认**不**包含 usage（只有非流式才有），
                    // 必须显式声明 `stream_options.include_usage = true`；
                    // 声明后最后一个 chunk 的 choices 是空数组、但带 usage 字段。
                    //
                    // 注意：**不是**所有网关都能容忍这个字段 —— 有的会直接 400
                    // 「unknown field stream_options」。所以它必须可关，
                    // 由降级梯度在失败后去掉。
                    if (includeUsage) {
                        put(
                            "stream_options",
                            buildJsonObject { put("include_usage", JsonPrimitive(true)) },
                        )
                    }
                }
                // null 表示**不发送**这个参数（用服务端默认值）
                reasoningEffort?.let { put("reasoning_effort", JsonPrimitive(it.wire)) }
                if (!toolsJson.isNullOrBlank()) {
                    put("tools", Json.parseToJsonElement(toolsJson))
                }
            }
        return payload.toString()
    }

    companion object {
        const val ID = "remote-openai-compatible"

        /**
         * 视觉降级时注入 system 的声明。
         *
         * 明确要求模型如实说明看不到图，而不是凭文字上下文编造图片内容 ——
         * 用户需要知道「这个模型看不了图、可换支持视觉的模型」，而不是收到一段幻觉描述。
         */
        private const val VISION_UNAVAILABLE_NOTICE =
            "注意：当前模型无法查看图片。请如实告诉用户你看不到随消息附带的图片，" +
                "建议换用支持视觉的模型，不要根据文件名或上下文编造图片里的内容。"

        /** 请求体是 JSON */
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val TAG = "RemoteAiProvider"
        private const val DONE_MARKER = "[DONE]"

        /**
         * `max_tokens` 的下限。
         *
         * 推理模型的思考过程与正文共用这个额度：给 1024 时它会全花在思考上、
         * 正文返回空串，被误判成「服务返回了空内容」。
         * 4096 够普通对话（用不满不多花钱）也够推理模型把话说完。
         */
        private const val MIN_MAX_TOKENS = 4096

        /**
         * 请求形状的降级梯度：从「全能力」到「最保守」。
         *
         * 顺序按「哪个字段最可能被拒」排：工具清单最挑模型（很多模型没有函数调用能力），
         * `stream_options` 最挑网关（不少自建网关把它当未知字段直接 400），
         * 思考强度只挑推理模型，`max_tokens` 最后（几乎所有家都认）。
         *
         * 最后一档改用**非流式** —— 个别网关的 SSE 实现本身就是坏的
         * （能返回 JSON，但 `Accept: text/event-stream` 时挂住或直接 500）。
         * 到这一档时前端不会再逐字出现，但至少能拿到答案，而不是一片报错。
         */
    }
}
