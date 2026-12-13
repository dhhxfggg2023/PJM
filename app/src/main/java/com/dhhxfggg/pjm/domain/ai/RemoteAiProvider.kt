package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.callAwait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
 * 远端 AI 提供方：OpenAI 兼容协议（POST {base_url}/chat/completions）。
 *
 * ### base_url 怎么拼（**不能自作聪明**）
 * 协议是「用户填的 base_url + /chat/completions」，**绝不自动补 /v1**：
 * DeepSeek 的官方 base_url 本来就没有 /v1，自动补会打到不存在的路径。
 * 但要先 trimEnd 斜杠 —— 智谱官方示例的 base_url 带尾斜杠，
 * 不裁剪会拼出 /v4//chat/completions。
 *
 * ### 凭据可以为空
 * Ollama 官方明说「客户端要求填 API key，但 Ollama 会忽略它」，
 * 所以 key 为空时**不发** Authorization 头，而不是判定成「不可用」。
 *
 * ### 流式里的工具提议是分片的
 * SSE 的 tool_calls 会被拆成多帧：工具名与参数分多次到达，按 index 排列。
 * 必须**整轮累加完**再交给闸门 —— 拿到半帧就执行会拿半个参数去调工具。
 * 累加结果放在 [pendingToolCalls]，由调用方在拿到结果之后读取。
 */
class RemoteAiProvider(
    private val context: Context,
    private val providerStore: AiProviderStore,
    private val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            // 流式要长：模型生成可能超过一分钟
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build(),
) : AiProvider {
    override val id: String = ID

    /**
     * 当前生效的服务配置。
     *
     * ### 档案是**唯一**的所有者
     * 「现在用哪个服务、哪个模型、哪个 Key」只有 [AiProviderStore] 知道。
     * 这里不读第二份配置 —— 两个来源迟早不一致，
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
                reason = "尚未配置 AI 服务地址",
            )
        }
        if (config.model.isBlank()) {
            return AiCapabilities(
                availability = AiAvailability.UNAVAILABLE,
                reason = "尚未配置模型名称",
            )
        }
        // 密钥库不可用且用户填了 key：明确报不可用，
        // 而不是悄悄把 key 丢掉后发一个必然 401 的请求。
        if (!AiCredentialStore.isAvailable && config.hasApiKey) {
            return AiCapabilities(
                availability = AiAvailability.UNAVAILABLE,
                reason = "设备密钥库不可用，无法安全保存 API Key",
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
                return@withContext AiResult.Unavailable("尚未配置 AI 服务")
            }
            // 与流式共用同一条降级梯度（见 [STREAM_VARIANTS] 与 generateStreaming 的注释）：
            // 两条路径各自写一套请求装配，迟早出现「流式能用、非流式报错」这种
            // 只在某一种模式下复现的问题。这里只把 `stream` 强制关掉，其余完全一致。
            var last: AiResult = AiResult.Failed("请求没有发出去")
            var lastRejected = false
            // 服务端已经明确拒绝思考强度：后面带它的档位一律跳过
            var skipReasoning = false
            STREAM_VARIANTS.forEachIndexed { index, variant ->
                val redundant = index > 0 && !variant.withTools && toolsJson.isNullOrBlank() && STREAM_VARIANTS[index - 1].withTools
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
     * 流式调用：逐块把增量文本回调给界面。
     *
     * 与 [generate] 分开而不是加参数：非流式路径不需要持有 SSE 连接，
     * 混在一起会让「关掉流式」变成运行时分支而不是两个明确入口。
     *
     * ### 请求被拒时逐级降级
     * OpenAI 兼容协议只是**接口形状**的约定，各家对可选字段的容忍度差得很远：
     * 有的网关收到不认识的 `stream_options` 直接 400；有的模型不支持 `tools`，
     * 带工具清单就报「该模型不支持函数调用」；新版推理模型还要求
     * `max_completion_tokens` 而不是 `max_tokens`。
     *
     * 把最完整的那一版请求**只发一次**行不通：任何一个字段不被接受就是一次失败 ——
     * 表现就是「聊天一直报错」，而错误里只有一串服务端原文，看不出是哪个字段的问题。
     * 所以按「能力从全到简」依次尝试，**只有 4xx（请求被拒）才降级**；
     * 网络错误、超时、5xx 换什么形状都一样，直接返回。
     *
     * 降级不丢用户内容：变化只发生在可选字段（工具清单、用量统计、思考强度、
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
                return@withContext AiResult.Unavailable("尚未配置 AI 服务")
            }
            var last: AiResult = AiResult.Failed("请求没有发出去")
            var lastRejected = false
            // 服务端已经明确拒绝思考强度：后面带它的档位一律跳过
            var skipReasoning = false
            STREAM_VARIANTS.forEachIndexed { index, variant ->
                // 「去掉工具」这一档在没有工具清单时与上一档完全一样，跳过免得白跑
                val redundant = index > 0 && !variant.withTools && toolsJson.isNullOrBlank() && STREAM_VARIANTS[index - 1].withTools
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
     * 视觉能力降级：请求带图、但所有档位都被服务端明确拒绝（4xx）时，
     * 去掉图片用最保守的非流式请求再试一次，让模型基于文字回答并如实说明看不到图。
     *
     * ### 为什么只处理 4xx
     * 网络断开、超时、5xx 的 `rejected=false` —— 去掉图片也救不回来，
     * 不能把它误判成「模型不支持看图」。那些错误原样返回给用户。
     * 只有服务端明确说「这个请求我不收」（4xx）才可能是视觉格式不被支持。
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
     * 一次请求的尝试结果。
     *
     * @property rejected 是否属于「服务端拒绝了请求的形状」（4xx）。
     *   网络错误、超时、5xx 都不算 —— 换个请求体也救不回来。
     */
    private data class Attempt(
        val result: AiResult,
        val rejected: Boolean = false,
        val status: Int = 0,
        /**
         * 被拒时服务端原文（截断）。
         *
         * 阶梯靠它**跳档**而不是逐级撞：服务端说 `reasoning` 不接受时，
         * 后面每一档只要还带着思考强度就必然同样被拒 —— 白撞两三次 400，
         * 而这几次请求里任何一次换成 5xx/断流，都会让阶梯提前返回那条错误，
         * 表现为「时不时提示不支持思考强度」。
         */
        val rejectDetail: String = "",
    )

    /**
     * 请求形状的降级梯度：从「全能力」到「最保守」。
     *
     * 顺序按「哪个字段最可能被拒」排：工具清单最挑模型，用量统计最挑网关，
     * 思考强度只挑推理模型，`max_tokens` 最后（几乎所有家都认它）。
     * 最后一档改用非流式 —— 个别网关的 SSE 实现本身就是坏的。
     */
    private data class RequestVariant(
        /** 日志里用的名字，出问题时能看出是哪一档 */
        val label: String,
        val stream: Boolean,
        val withTools: Boolean,
        val withStreamOptions: Boolean,
        val withReasoning: Boolean,
        val withMaxTokens: Boolean,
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
                        message = "服务地址不合法：" + (it.message ?: ""),
                        cause = it,
                    ),
                )
            }
        return if (stream) streamOnce(httpRequest, onDelta) else nonStreamOnce(httpRequest)
    }

    /**
     * 非流式的一次调用：降级的最后一档用它（个别网关根本不支持 SSE）。
     *
     * 走 [callAwait] 而不是阻塞式的 `execute()`：取消要能真的落到连接上。
     * 协程取消本身是 [CancellationException]，它必须**原样抛出** ——
     * 被下面的 catch 转成 [AiResult.Failed] 就成了「用户已放弃、界面却收到一条错误」。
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
                        result = AiResult.Failed(message = serverMessage(response.code, detail)),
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
                            result = AiResult.Failed(message = "服务端在 200 响应里返回了错误：" + serverError),
                            // 让阶梯继续换形状重试：这类网关往往只在某个字段上翻脸
                            rejected = true,
                            rejectDetail = raw.take(300),
                        )
                    } else {
                        val calls = parseToolCalls(raw)
                        val text = parseNonStreaming(raw)
                        // 有工具提议时正文可能是空的：那是「模型要先查再答」，不是空响应。
                        if (calls.isEmpty() && text.isBlank()) {
                            Attempt(AiResult.Failed(EMPTY_RESPONSE_MESSAGE))
                        } else {
                            val usage =
                                runCatching {
                                    parseUsage(Json.parseToJsonElement(raw).jsonObject["usage"] as? JsonObject)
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
            Attempt(AiResult.Failed(message = describeNetworkFailure(e), cause = e))
        }

    /**
     * 把服务端的 4xx 原文翻译成「用户能动手改」的一句话。
     *
     * 直接把 `{"error":{"message":"...","type":"invalid_request_error"}}` 丢给用户
     * 等于没报错：他不知道该改模型、改地址，还是这个模型就是不支持工具。
     */
    private fun serverMessage(
        code: Int,
        detail: String,
    ): String {
        val hint =
            when {
                // 400 里最常见的三种：字段不被支持、模型名不对、模型不支持函数调用
                code == 400 && detail.contains("tool", ignoreCase = true) ->
                    "这个模型可能不支持工具调用（已自动改用不带工具的请求再试）"
                code == 400 && detail.contains("max_completion_tokens", ignoreCase = true) ->
                    "服务不接受 max_tokens；已自动改用不带 max_tokens 的请求再试"
                code == 400 && detail.contains("reasoning_content", ignoreCase = true) ->
                    "网关要求把上一轮的推理过程（reasoning_content）原样回传；" +
                        "本轮已补齐，仍失败的话换一个非思考模型试"
                code == 400 && detail.contains("reasoning", ignoreCase = true) ->
                    "这个模型不支持所选思考强度，请在模型列表里改成「不指定」"
                code == 401 || code == 403 -> "API Key 无效或没有权限，请到设置里重新填写"
                code == 404 ->
                    "接口地址不对：填服务商给的 base_url（例如 https://api.deepseek.com），" +
                        "程序会接 /chat/completions；不要自行补 /v1，除非服务商明确要求"
                code == 413 -> "上下文太长，试试新建一个会话"
                code == 429 -> "请求太频繁或额度用完了"
                code in 500..599 -> "服务端出错了，稍后重试"
                else -> null
            }
        val body = detail.take(200)
        return buildString {
            append("服务返回 ")
            append(code)
            if (hint != null) {
                append("：")
                append(hint)
            }
            if (body.isNotBlank()) {
                if (hint == null) append("：") else append("（原文：")
                append(body)
                if (hint != null) append("）")
            }
        }
    }

    /** 网络异常 → 可读原因。`null message` 的异常（如连接被重置）原本会显示成空白 */
    private fun describeNetworkFailure(e: Exception): String =
        when (e) {
            is java.net.UnknownHostException -> "连不上服务器：域名解析失败，检查地址与网络"
            is java.net.SocketTimeoutException -> "连接超时：服务端没有响应"
            is javax.net.ssl.SSLException -> "HTTPS 握手失败：证书或代理有问题"
            is java.io.IOException -> "网络中断：" + (e.message ?: e.javaClass.simpleName)
            else -> e.message ?: e.javaClass.simpleName
        }

    /**
     * 流式的一次调用。
     *
     * 返回 [Attempt] 而不是裸 [AiResult]：调用方要靠 `rejected` 判断
     * 「换个请求形状再试有没有意义」。SSE 的 `onOpen` 拿到的是**响应头**，
     * 那里就能看到 4xx —— 此时正文流还没开始，降级重试不会重复吐字。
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
        val builders = ConcurrentHashMap<Int, ToolCallBuilder>()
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
        val sawFinishReason = AtomicBoolean(false)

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
         * 一轮结束时的统一判定：正文、推理、工具提议三者**全空**才算空响应。
         *
         * `[DONE]`、正常断开、失败三处收尾都走这里，条件只写一份，不会三处漂移。
         * 全空时**不能**交 [AiResult.Success]：正文是空串的成功结果在上层看来和
         * 「模型回了空话」无法区分，界面既没有回答也没有报错。
         *
         * @param emptyFailure 三者全空时返回的结果。失败分支手里有更具体的原因
         *   （HTTP 状态码、网络异常）就传进来，免得统一文案盖掉真正的线索。
         */
        fun finishResult(emptyFailure: AiResult = AiResult.Failed(EMPTY_RESPONSE_MESSAGE)): AiResult = if (hasContent()) success() else emptyFailure

        // 当前这条 SSE 连接。收到 `[DONE]` 后要主动 cancel()：服务端发完 `[DONE]`
        // 未必立刻断开，不关就一直挂到 readTimeout；服务端之后再推事件，
        // 还会往一个已经结束的会话里追加内容。
        var activeSource: EventSource? = null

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
                                // 对用户没有任何可操作性，得让 serverMessage() 翻译。
                                val detail =
                                    runCatching { response.body?.string()?.take(300) }
                                        .getOrNull()
                                        .orEmpty()
                                rejectStatus.set(response.code)
                                rejectDetail.set(detail)
                                resumeOnce(
                                    AiResult.Failed(message = serverMessage(response.code, detail)),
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
                                val result =
                                    if (hasContent() && !sawFinishReason.get()) {
                                        success().copy(truncated = true)
                                    } else {
                                        finishResult()
                                    }
                                resumeOnce(result)
                                // 恢复之后再主动关连接：服务端发完 [DONE] 未必立刻断开，
                                // 不关就一直挂到 readTimeout，之后推的事件还会落到已结束的会话上。
                                // cancel() 会回调 onFailure，但 resumeOnce 的 CAS 已经占住恢复权，
                                // 已经恢复的协程不会被第二次恢复。
                                activeSource?.cancel()
                                return
                            }
                            val chunk = parseChunk(data)
                            // 服务端在 200 的流里塞了一条错误（`data: {"error":…}`）：
                            // 它不是回答，必须按「请求被拒」收场 —— 一是把真正的理由
                            // 交给用户，二是让降级阶梯继续换请求形状重试。
                            // 当成空块跳过的话，整轮只剩「服务返回了空内容」。
                            if (chunk.error != null) {
                                rejectedByBody.set(true)
                                rejectDetail.set(chunk.error)
                                PjmLogger.w(TAG, "流里返回错误体: ${chunk.error}")
                                resumeOnce(
                                    AiResult.Failed(message = "服务端在流里返回了错误：" + chunk.error),
                                )
                                activeSource?.cancel()
                                return
                            }
                            // 用量必须**先**收下：带用量的 chunk 没有 choices，
                            // 也不会有正文/工具分片，走到下面任何一支都不会再处理它。
                            if (chunk.finishReason != null) sawFinishReason.set(true)
                            if (chunk.usage.hasData) usage.set(chunk.usage)
                            if (chunk.content.isNotEmpty()) {
                                collected.append(chunk.content)
                                onDelta(chunk.content)
                            }
                            if (chunk.reasoning.isNotEmpty()) {
                                reasoning.append(chunk.reasoning)
                            }
                            chunk.toolCalls.forEach { piece ->
                                val builder =
                                    builders.computeIfAbsent(piece.index) { ToolCallBuilder() }
                                if (piece.id.isNotEmpty()) builder.id = piece.id
                                if (piece.name.isNotEmpty()) builder.name = piece.name
                                builder.arguments.append(piece.argumentsDelta)
                            }
                        }

                        override fun onClosed(eventSource: EventSource) {
                            // 服务没发 [DONE] 就断开：已收到的内容仍然算结果，全空则按空响应处理。
                            // 但如果连 finish_reason 都没见过，这条流只是「被干净地掐断」——
                            // 内容必须标成截断，不能伪装成完整回答（见 sawFinishReason）。
                            val result =
                                if (hasContent() && !sawFinishReason.get()) {
                                    success().copy(truncated = true)
                                } else {
                                    finishResult()
                                }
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
                                            code > 0 -> serverMessage(code, detail)
                                            t is Exception -> describeNetworkFailure(t)
                                            else -> t?.message ?: "连接失败"
                                        },
                                    cause = t,
                                )
                            // 走到这里三者必然全空，交给统一判定保留上面更具体的原因。
                            resumeOnce(finishResult(failure))
                        }
                    }
                val factory = EventSources.createFactory(client)
                val eventSource = factory.newEventSource(httpRequest, listener)
                activeSource = eventSource
                continuation.invokeOnCancellation { eventSource.cancel() }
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

    /**
     * 非流式响应里的工具提议：取 choices[0].message.tool_calls。
     *
     * 若模型要调工具，content 可能是空的 —— 这时不能判成「空响应」。
     */
    private fun parseToolCalls(body: String): List<AiToolCall> =
        runCatching {
            val choices = Json.parseToJsonElement(body).jsonObject["choices"]?.jsonArray ?: return@runCatching emptyList()
            val first = choices.firstOrNull()?.jsonObject ?: return@runCatching emptyList()
            val calls = first["message"]?.jsonObject?.get("tool_calls")?.jsonArray ?: return@runCatching emptyList()
            calls.mapNotNull { element ->
                val c = element.jsonObject
                val fn = c["function"]?.jsonObject ?: return@mapNotNull null
                AiToolCall(
                    id = c["id"]?.jsonPrimitive?.content.orEmpty(),
                    name = fn["name"]?.jsonPrimitive?.content.orEmpty(),
                    arguments = fn["arguments"]?.jsonPrimitive?.content.orEmpty(),
                )
            }
        }.getOrElse {
            PjmLogger.w(TAG, "解析工具调用提议失败", it)
            emptyList()
        }

    /** 非流式响应：取 choices[0].message.content */
    private fun parseNonStreaming(body: String): String =
        runCatching {
            val choices = Json.parseToJsonElement(body).jsonObject["choices"]?.jsonArray ?: return@runCatching ""
            val first = choices.firstOrNull()?.jsonObject ?: return@runCatching ""
            first["message"]
                ?.jsonObject
                ?.get("content")
                ?.jsonPrimitive
                ?.content
                .orEmpty()
        }.getOrElse {
            PjmLogger.w(TAG, "解析 AI 响应失败", it)
            ""
        }

    /**
     * 解析一块 SSE 数据：正文增量 + 工具调用分片 + token 用量。
     *
     * 解析失败只跳过这一块 —— OpenAI 官方说明开
     * stream_options.include_usage 时最后一个 chunk 的 choices 可能是**空数组**，
     * 不显式处理就会 NPE。
     *
     * ### 用量那一块要**先**读 usage 再看 choices
     * 带用量的那个 chunk 的 `choices` 是空数组。若照「先取 choices，拿不到就
     * 直接返回 EMPTY」的老写法，usage 永远读不到 —— 统计功能会静默失效，
     * 而且没有任何报错可查。
     */
    private fun parseChunk(data: String): Chunk =
        runCatching {
            val root = Json.parseToJsonElement(data).jsonObject
            // 错误体优先读：它没有 choices，也没有增量，但**必须**被带出去
            // （理由见 [Chunk.error]）。
            val error = serverErrorOf(root)
            // usage 必须放在 choices 之前解析：带用量的 chunk 没有 choices。
            val usage = parseUsage(root["usage"] as? JsonObject)
            // 四个提前返回都用**具名参数**：`Chunk` 的前两个参数（content / toolCalls）
            // 没有默认值，只给 usage 会编译不过 —— 这里要的是「其他字段都是空」。
            val emptyWithUsage = { Chunk(content = "", toolCalls = emptyList(), usage = usage, error = error) }
            val choices = root["choices"]?.jsonArray ?: return@runCatching emptyWithUsage()
            val first = choices.firstOrNull()?.jsonObject ?: return@runCatching emptyWithUsage()
            val delta = first["delta"]?.jsonObject ?: return@runCatching emptyWithUsage()
            val content = sanitizeDelta(delta["content"]?.jsonPrimitive?.content.orEmpty())
            // 推理过程：各家字段名不同（reasoning_content / reasoning），
            // 都收。取不到就是空，不影响正文。
            val reasoning =
                delta["reasoning_content"]?.jsonPrimitive?.content
                    ?: delta["reasoning"]?.jsonPrimitive?.content
                    ?: ""
            // finish_reason 只在最后一个 choices 里出现；空增量块里也会带。
            // JsonNull 的 content 是字符串 "null"，必须排除。
            val finishReason = first["finish_reason"]?.jsonPrimitive?.content?.takeIf { it != "null" }
            val calls =
                delta["tool_calls"]?.jsonArray?.mapNotNull { element ->
                    val c = element.jsonObject
                    val fn = c["function"]?.jsonObject
                    ChunkToolCall(
                        index = c["index"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                        id = c["id"]?.jsonPrimitive?.content.orEmpty(),
                        name =
                            fn
                                ?.get("name")
                                ?.jsonPrimitive
                                ?.content
                                .orEmpty(),
                        argumentsDelta =
                            fn
                                ?.get("arguments")
                                ?.jsonPrimitive
                                ?.content
                                .orEmpty(),
                    )
                } ?: emptyList()
            Chunk(
                content = content,
                toolCalls = calls,
                reasoning = reasoning,
                usage = usage,
                error = error,
                finishReason = finishReason,
            )
        }.getOrElse {
            PjmLogger.w(TAG, "解析流式增量失败（跳过该块）", it)
            Chunk.EMPTY
        }

    /**
     * 从响应里读 token 用量。
     *
     * ### 为什么字段名要认这么多个
     * OpenAI 兼容协议只规定了 `prompt_tokens` / `completion_tokens`，
     * **缓存命中**是各家自己加的非标准字段，而且名字互相不认：
     *
     * | 厂商 | 缓存字段 |
     * |---|---|
     * | OpenAI / 多数网关 | `prompt_tokens_details.cached_tokens` |
     * | DeepSeek | `prompt_cache_hit_tokens` |
     * | Anthropic 兼容 | `cache_read_input_tokens` |
     * | 部分网关 | `cached_tokens` 直接放顶层 |
     *
     * 只认一种的话，「缓存输入」在别家永远显示不出来 —— 而那恰恰是**最省钱**
     * 的一项（命中部分通常按 1/10 计价），用户最该看到它。
     * 依次尝试，取到就用；都取不到就是 0（不显示，不估算）。
     *
     * 推理 token 同理（`reasoning_tokens` 有的在顶层、有的在
     * `completion_tokens_details` 里）。
     *
     * 读不到就是 [AiTokenUsage.NONE]：**不估算** —— 估算的数字会被用户当真。
     */
    private fun parseUsage(usage: JsonObject?): AiTokenUsage {
        if (usage == null) return AiTokenUsage.NONE

        fun intOf(key: String): Int = (usage[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0

        fun fromDetails(
            container: String,
            key: String,
        ): Int = ((usage[container] as? JsonObject)?.get(key) as? JsonPrimitive)?.content?.toIntOrNull() ?: 0

        val reasoning =
            intOf("reasoning_tokens").takeIf { it > 0 }
                ?: fromDetails("completion_tokens_details", "reasoning_tokens")
        // 缓存命中：四种写法逐个试，第一个 > 0 的胜出。
        // 不累加 —— 它们描述的是**同一件事**，累加会算成两倍。
        val cached =
            listOf(
                fromDetails("prompt_tokens_details", "cached_tokens"),
                intOf("prompt_cache_hit_tokens"),
                intOf("cached_tokens"),
                intOf("cache_read_input_tokens"),
            ).firstOrNull { it > 0 } ?: 0

        return AiTokenUsage(
            promptTokens = intOf("prompt_tokens"),
            completionTokens = intOf("completion_tokens"),
            reasoningTokens = reasoning,
            // 缓存命中不可能超过输入总量（个别网关口径不一致时兜一下，
            // 否则界面会显示「缓存 150%」，一眼就是 bug）
            cachedTokens = cached.coerceAtMost(intOf("prompt_tokens").coerceAtLeast(0)),
        )
    }

    /** 累加一个流式工具调用的分片 */
    private class ToolCallBuilder {
        var id: String = ""
        var name: String = ""
        val arguments: StringBuilder = StringBuilder()

        fun toCall(): AiToolCall = AiToolCall(id = id, name = name, arguments = arguments.toString())
    }

    /** 一块 SSE 数据的解析结果 */
    private data class Chunk(
        val content: String,
        val toolCalls: List<ChunkToolCall>,
        /** 推理过程增量 */
        val reasoning: String = "",
        /** token 用量（只有最后一个 chunk 会带） */
        val usage: AiTokenUsage = AiTokenUsage.NONE,
        /**
         * 服务端把错误塞在流里时（`data: {"error":{...}}`）的原文。
         *
         * 非空时这一块**没有任何可用增量** —— 它不是回答的一部分。
         * 调用方必须按「请求被拒」收场（见 [streamOnce] 的 onEvent），
         * 而不是当空块跳过：跳过的话整轮的结论只剩一句「服务返回了空内容」，
         * 真正的拒绝理由（到底哪个字段不被接受）被丢掉，降级阶梯也不会继续降级。
         */
        val error: String? = null,
        /**
         * 服务端声明的结束原因（`choices[0].finish_reason`）。
         *
         * 只在最后一块出现。非空表示「服务端认为这一轮说完了」；
         * 为空且流被干净关闭时，内容可能只是被网关提前掐断的半截。
         */
        val finishReason: String? = null,
    ) {
        companion object {
            val EMPTY = Chunk("", emptyList())
        }
    }

    /** 一块 SSE 数据里的工具调用分片 */
    private data class ChunkToolCall(
        val index: Int,
        val id: String,
        val name: String,
        val argumentsDelta: String,
    )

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
         * 一条响应里正文、推理、工具提议三者全空时的统一文案。
         *
         * 这种情况必须走失败而不是成功：空正文的成功结果在上层看起来和「模型回了空话」
         * 一样，界面既没有回答也没有报错。
         */
        private const val EMPTY_RESPONSE_MESSAGE = "服务返回了空内容"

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
        private val STREAM_VARIANTS =
            listOf(
                // 1. 全能力：工具 + 用量统计 + 思考强度 + 输出上限，流式
                RequestVariant(
                    label = "full",
                    stream = true,
                    withTools = true,
                    withStreamOptions = true,
                    withReasoning = true,
                    withMaxTokens = true,
                ),
                // 2. 去掉工具清单：模型不支持函数调用时最常见的那次 400
                RequestVariant(
                    label = "no-tools",
                    stream = true,
                    withTools = false,
                    withStreamOptions = true,
                    withReasoning = true,
                    withMaxTokens = true,
                ),
                // 3. 再去掉 stream_options：网关不认这个字段
                RequestVariant(
                    label = "no-stream-options",
                    stream = true,
                    withTools = false,
                    withStreamOptions = false,
                    withReasoning = true,
                    withMaxTokens = true,
                ),
                // 4. 再去掉思考强度：模型不支持 reasoning_effort
                RequestVariant(
                    label = "no-reasoning",
                    stream = true,
                    withTools = false,
                    withStreamOptions = false,
                    withReasoning = false,
                    withMaxTokens = true,
                ),
                // 5. 最保守的非流式：只留 model + messages
                RequestVariant(
                    label = "minimal-non-stream",
                    stream = false,
                    withTools = false,
                    withStreamOptions = false,
                    withReasoning = false,
                    withMaxTokens = false,
                ),
            )
    }
}

/**
 * 清洗流式 delta 的正文增量。
 *
 * 有的模型（尤其经中转网关的推理模型）在多轮工具调用后会吐出**字面字符串 "null"**
 * 的增量（不是 JSON null，是 n-u-l-l 四个字符）。它一旦被拼进正文：
 *  1. 下一轮会作为历史回喂给模型；
 *  2. 模型看到自己说过 null，继续照抄，越滚越多——
 *     聊天里成片的 `nullnullnullnull` 就是这样滚出来的。
 *
 * 这里把「整块恰为 null」的增量丢掉，截断这条自我强化的链。
 * 只丢孤立的一整块：正常正文里出现 "null" 这个词（用户在问 JSON 的 null）
 * 是合法内容，"null" 不会独占整个 delta，不会被误删。
 */
internal fun sanitizeDelta(raw: String): String = if (raw.equals("null", ignoreCase = true)) "" else raw

/**
 * 从**已解析的**响应体里取服务端错误原文；不是错误体时返回 null。
 *
 * ### 为什么需要它
 * OpenAI 兼容协议把错误放在 `error` 字段里，但**状态码不一定是 4xx**：
 * 网关把上游的拒绝原样包一层 200 是常见做法，也有中转站把 401 变成 200。
 * 只按状态码判断会把它当成一次成功的请求 —— 流式路径解析不出任何增量，
 * 整轮的结论只剩一句「服务返回了空内容」，真正的理由（到底哪个字段不被接受）
 * 被丢掉，而「换个请求形状再试」的降级阶梯也因此停在第一档。
 *
 * 两种形状都认：`{"error":{"message":"…"}}` 与 `{"error":"…"}`。
 */
internal fun serverErrorOf(root: JsonObject): String? {
    val error = root["error"] ?: return null
    if (error is JsonNull) return null
    val text =
        when (error) {
            is JsonObject -> (error["message"] as? JsonPrimitive)?.content
            else -> (error as? JsonPrimitive)?.content
        }.orEmpty()
    // 没有 message 就整段给出去：网关自定义的错误体里常常只有 code / hint，
    // 丢掉它们等于把唯一可查的线索扔掉。
    return text.ifBlank { error.toString() }.take(300)
}

/** 响应体（原始字符串）里是否有服务端错误；不是 JSON、或没有 error 字段时返回 null */
internal fun serverErrorInBody(raw: String): String? = runCatching { serverErrorOf(Json.parseToJsonElement(raw).jsonObject) }.getOrNull()

/**
 * 这个异常是不是「2xx，但 Content-Type 不是 event-stream」。
 *
 * okhttp-sse 在那种情况下抛 `IOException("Invalid content-type: …")`，而没有给
 * 单独的异常类型 —— 回调里只有一个 [Throwable]。所以按文案判断。
 *
 * 判据只用来**放宽**降级阶梯（判错时的行为退回今天：不重试），
 * 不会造成任何新的失败，因此可以接受它依赖对方的实现细节。
 */
internal fun isInvalidEventStream(t: Throwable?): Boolean = t is java.io.IOException && t.message?.contains("content-type", ignoreCase = true) == true

/**
 * 这个响应是不是事件流（`text/event-stream`）。
 *
 * 与 [isInvalidEventStream] 一起用：那个认异常文案，这个认响应头。
 * 实测 okhttp-sse 在「2xx 但不是事件流」时传的异常是 **null**，
 * 只看异常会漏掉这一类网关（`RemoteAiProviderHttpTest` 钉着）。
 */
internal fun Response.isEventStream(): Boolean {
    val type = body?.contentType() ?: return false
    return type.type.equals("text", ignoreCase = true) && type.subtype.equals("event-stream", ignoreCase = true)
}

/**
 * 待配对的一条工具结果：调用标识、工具名、正文，以及**产出这次调用的推理过程**。
 *
 * 最后一项是为了满足 DeepSeek 思考模式的协议：声明了 tool_calls 的 assistant
 * 必须带回 `reasoning_content`。本项目不落库那条 assistant（它只有空正文 +
 * 调用清单），所以把推理过程存在配对的工具行上，装配时取回来。
 */
private data class PendingTool(
    val callId: String,
    val toolName: String,
    val content: String,
    val reasoning: String?,
)

/**
 * 服务端的拒绝原文里是否明确提到了思考强度。
 *
 * 判据故意做得**窄**：只认服务端原文里的 `reasoning`（大小写无关）。
 * 不要在这里加「猜测」——例如看到 `unsupported parameter` 就认定是它，
 * 那会把工具、max_tokens 之类的问题也误判成思考强度，跳过本来该试的档位。
 *
 * ### 必须排除 `reasoning_content`
 * 这是另一件事：DeepSeek 思考模式要求把上一轮的 `reasoning_content` 回传，
 * 漏了会 400 ——「The `reasoning_content` in the thinking mode must be passed back」。
 * 那不是「不支持思考强度」，按不支持处理会：
 * 1. 跳过后面本来能用的档位；
 * 2. 给用户一句**错误**的建议（「改成『不指定』」），照做也没用。
 * 实机复现过这条误判，见 2026-12-11 的聊天记录。
 */
internal fun isReasoningRejection(rejectDetail: String): Boolean =
    rejectDetail.contains("reasoning", ignoreCase = true) &&
        !rejectDetail.contains("reasoning_content", ignoreCase = true)

/**
 * 这一档是否该被跳过：服务端已拒绝思考强度，且这一档仍然要发它。
 *
 * 单独抽成函数是为了**能被测试钉住**：阶梯的整体行为依赖 HTTP 假网关，
 * 但「哪一档该跳过」这个判断是可以脱离网络验证的，而且它正是
 * 「时不时提示不支持思考强度」那条缺陷的修复点。
 */
internal fun shouldSkipVariant(
    withReasoning: Boolean,
    skipReasoning: Boolean,
): Boolean = skipReasoning && withReasoning

/**
 * 把 [AiRequest] 装配成 OpenAI 协议的 `messages` 数组。
 *
 * ### 工具结果**必须**配一条声明了 tool_calls 的 assistant 消息
 * OpenAI 协议规定：`role=tool` 的消息只能作为对**上一条 assistant
 * 消息里某个 tool_calls 条目**的回答。少了那条 assistant 消息，
 * 网关不报错、而是**静默丢掉这条 tool 消息** —— 模型因此完全看不到
 * 工具结果，回答「我无法查看日志」，而工具明明跑成功了、库里也存着完整结果。
 *
 * 本项目不把「提议调工具」的那条 assistant 消息落库（它对用户没有展示价值），
 * 所以这里**在装配请求时补出**它：连续的工具消息前，合成一条空正文 +
 * tool_calls 的 assistant 消息，id 取各条自己的 `toolCallId`。
 *
 * ### 为什么连续的 tool 消息共享一条 assistant
 * 逐条补会造出 `assistant([a]) / tool(a) / assistant([b]) / tool(b)`
 * 这种「一问一答拆成两轮」的形状 —— 协议上合法但语义被切碎，
 * 模型会以为中间又调了一次工具。
 *
 * 抽成顶层纯函数是为了能单独测：入参 → JSON，不需要 Context / OkHttp。
 */
internal fun buildMessages(
    request: AiRequest,
    /**
     * 是否回填 `reasoning_content`。
     *
     * **只在请求带 `tools` 时为 true** —— 这是 DeepSeek 思考模式的协议要求：
     * 带 `tools` 时每一轮 assistant 的 `reasoning_content` 都必须完整回传，
     * 漏了就是 400；不带 `tools` 时不需要，传了也会被忽略（但别的网关可能不认这个
     * 非标准字段，所以不带工具时**不发**）。
     */
    echoReasoning: Boolean = false,
    /**
     * 请求里是否带了 `tools`。
     *
     * `assistant.tool_calls` / `role=tool` 只有在同一个请求里声明了 `tools` 时才成立。
     * 不带工具时仍然回放它们会造出一个协议上自相矛盾的请求：
     * - DeepSeek 思考模式：带 tool_calls 的 assistant 必须回传 reasoning_content，
     *   而「不带工具」这一档正是为了绕开不受支持的字段，结果反而被 400 拦住；
     * - 不支持函数调用的网关：tool 消息要么被拒、要么被静默丢掉。
     *
     * 所以调用方在 `buildRequestBody` 里让两者同进同退：没带 tools 时，
     * 工具段退化成一条**普通 assistant 文本**（说明这里曾有工具调用、结果被省略），
     * 而不是假装还能回放。这是「让对话能继续」的取舍：宁可丢一段工具输出，
     * 也不要为了它把整轮卡死在 400 上。
     */
    replayToolCalls: Boolean = true,
): JsonArray {
    // 连续工具消息的缓冲：(tool_call_id, 工具名, 正文, 这一轮产出这些调用的推理过程)
    val pending = mutableListOf<PendingTool>()

    // 把攒着的工具段整体冲进 sink。
    //
    // 参数类型是 JsonArrayBuilder 而不是 JsonArray：这一组消息要**按序拼进**
    // 正在构造的数组里，不是拼成一个独立数组再合并。
    fun flushTools(sink: kotlinx.serialization.json.JsonArrayBuilder) {
        if (pending.isEmpty()) return
        // ### 两种情况不能原样回放工具段
        //
        // 1. **请求没带 tools**（`replayToolCalls = false`）：
        //    assistant.tool_calls / role=tool 与「没有 tools 的请求」互相矛盾。
        //    降级阶梯的 no-tools 档正是为了绕开不被接受的字段，若这里继续回放
        //    工具调用，就会把一个普通 400 变成「reasoning_content 必须回传」的
        //    假错 —— 用户最后看到的错误完全指不到真正的原因。
        // 2. **拿不到推理过程**：带 tools 的请求里，声明了 tool_calls 的 assistant
        //    必须带回 `reasoning_content`（DeepSeek 思考模式）。没有它的两种情况：
        //    修复前落库的老数据、以及模型这次根本没吐推理（部分网关不返回）。
        //    这时发空串照样 400 —— 实机见到过：同一句话，历史里有这种行就必定失败，
        //    换一个新会话就正常。
        //
        // 两种都整组退化成**一条普通 assistant 文本**：它没有 tool_calls，
        // 也就不触发「必须回传推理过程」的校验。工具输出会被省略 ——
        // 这是有意的取舍：让对话能继续，而不是为了保留一段旧工具输出卡死整轮。
        val replayable =
            replayToolCalls && (!echoReasoning || pending.any { !it.reasoning.isNullOrBlank() })
        if (!replayable) {
            sink.add(
                buildJsonObject {
                    put("role", JsonPrimitive("assistant"))
                    put(
                        "content",
                        JsonPrimitive(
                            "（此处曾调用工具 " +
                                pending.joinToString("、", transform = { it.toolName }) +
                                "，但这些调用与结果无法在本次请求里回放，已省略）",
                        ),
                    )
                },
            )
            pending.clear()
            return
        }
        // 1. 先把「声明了这些调用的 assistant」补出来
        sink.add(
            buildJsonObject {
                put("role", JsonPrimitive("assistant"))
                // 只调工具、还没有正文 —— 空串而不是 null，
                // 部分网关对 null content 的容忍度不一致。
                put("content", JsonPrimitive(""))
                if (echoReasoning) {
                    // 这一轮「为什么去调工具」的思考过程。DeepSeek 要求它随
                    // 声明了 tool_calls 的 assistant 一起回传，否则 400。
                    put("reasoning_content", JsonPrimitive(pending.firstNotNullOfOrNull { it.reasoning } ?: ""))
                }
                put(
                    "tool_calls",
                    buildJsonArray {
                        pending.forEach { call ->
                            add(
                                buildJsonObject {
                                    put("id", JsonPrimitive(call.callId))
                                    put("type", JsonPrimitive("function"))
                                    put(
                                        "function",
                                        buildJsonObject {
                                            // 名字必须和 tool 消息背后的工具一致，
                                            // 否则网关会判成无效请求。
                                            put("name", JsonPrimitive(call.toolName))
                                            // 当初的参数没有落库，给空对象不撒谎 ——
                                            // 模型靠 tool 正文本身就能继续。
                                            put("arguments", JsonPrimitive("{}"))
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            },
        )
        // 2. 再把这些工具结果逐条放上去
        pending.forEach { tool ->
            sink.add(
                buildJsonObject {
                    put("role", JsonPrimitive("tool"))
                    put("content", JsonPrimitive(tool.content))
                    put("tool_call_id", JsonPrimitive(tool.callId))
                },
            )
        }
        pending.clear()
    }

    // 本轮的图片输入：单图协议位 + 多图附件合并成一个清单。
    // 合并是为了让它们落进**同一条**多模态消息；拆成两条会变成两次发言。
    val visionImages =
        buildList {
            request.inputImage?.takeIf { it.isNotEmpty() }?.let {
                val mime = request.inputMimeType?.takeIf { m -> m.isNotBlank() } ?: "image/jpeg"
                add(ToolImage(it, mime))
            }
            addAll(request.inputImages)
        }

    // 有图时本轮提问要随图合并发出，因此 history 中**最后一条**同内容的用户消息要跳过。
    //
    // 只认最后一条，不按内容全局去重：用户连着两次问「继续」是正常的，
    // 两条都该保留。真正要丢弃的只有「本轮那句话在 history 里的副本」。
    val currentTurnDedupIndex =
        if (visionImages.isNotEmpty() && !request.inputText.isNullOrBlank()) {
            request.history.indexOfLast { it.role == AiTurn.ROLE_USER && it.content == request.inputText }
        } else {
            -1
        }

    return buildJsonArray {
        add(
            buildJsonObject {
                put("role", JsonPrimitive("system"))
                put("content", JsonPrimitive(request.prompt))
            },
        )
        request.history.forEachIndexed { historyIndex, message ->
            val callId = message.toolCallId?.takeIf { it.isNotBlank() }
            // 有图时，本轮那条提问会随图合并成一条 multimodal 消息（见下），
            // 所以 history 里与它**同一条**的用户消息要在这里跳过。
            //
            // 为什么去重放在这一层：装配函数自己就该保证「一句话只发一次」，
            // 依赖调用方先把历史裁剪干净，等于把不变量交给了每个调用点 ——
            // 漏一处就是模型收到两遍同样的问题。
            if (historyIndex == currentTurnDedupIndex) return@forEachIndexed
            if (message.isToolResult) {
                if (callId == null) {
                    // 没有调用标识的老数据无法配对：在配对上下文里它是无效消息，
                    // 发出去只会被网关拒（400）或被静默丢弃。降级成一段**明确的说明**
                    // 比悄悄丢掉更诚实 —— 模型知道这里曾有工具输出，只是读不到内容。
                    add(
                        buildJsonObject {
                            put("role", JsonPrimitive("assistant"))
                            put("content", JsonPrimitive("（此处有一条工具输出，但缺少调用标识，无法配对）"))
                            if (echoReasoning) put("reasoning_content", JsonPrimitive(""))
                        },
                    )
                } else {
                    pending.add(PendingTool(callId, message.toolName ?: "tool", message.content, message.reasoning))
                }
                return@forEachIndexed
            }
            // 遇到非工具消息：先把攒着的工具段整体冲出去
            flushTools(this)
            // 文档直传：这条消息引用了服务端的文件 id（先上传解析、再引用）。
            // 必须**每一轮**都带上：服务端只认 file_id，历史里丢了引用，
            // 模型从这一轮起就看不到那份文档了。
            if (message.fileIds.isNotEmpty()) {
                addUserContentParts(
                    sink = this,
                    text = message.content,
                    images = message.images,
                    fileIds = message.fileIds,
                )
                return@forEachIndexed
            }
            if (message.images.isNotEmpty()) {
                // 工具取回的图片：作为一条多模态 user 消息，content 是文本 + 多张图。
                // 这样模型在看到工具文本结果后能真正"看见"这些图。
                addMultimodalUser(this, message.content, message.images)
            } else {
                add(
                    buildJsonObject {
                        put("role", JsonPrimitive(message.role))
                        put("content", JsonPrimitive(message.content))
                        // 带工具时，**每一条** assistant 都要回填 reasoning_content，
                        // 包括「这一轮没调工具」的最终回答 —— 官方文档明确要求
                        // 「even for turns where the model did not perform a tool call」。
                        // 老数据没有推理过程时发空串：服务端校验的是有没有回传。
                        if (echoReasoning && message.role == AiTurn.ROLE_ASSISTANT) {
                            put("reasoning_content", JsonPrimitive(message.reasoning ?: ""))
                        }
                    },
                )
            }
        }
        flushTools(this)
        // 本轮提问：有图时由下面的多模态分支**一并**发出，
        // 这里不能先发一条纯文本 —— 否则图文同时存在时同一句话会发两遍，
        // 模型会以为用户把问题重复说了一次。
        // 用合并后的清单判断有没有图：只看 `inputImage` 会漏掉聊天附件
        // （`inputImages`）—— 那样本轮提问会被当成纯文本先发一次，
        // 而图片分支又认为「没图」，整批附件就此静默消失。
        val hasImage = visionImages.isNotEmpty()
        request.inputText?.takeIf { it.isNotBlank() && !hasImage }?.let {
            add(
                buildJsonObject {
                    put("role", JsonPrimitive("user"))
                    put("content", JsonPrimitive(it))
                },
            )
        }
        // 图片输入：必须是**一条** user 消息，content 是数组（文本 + 图片）。
        //
        // ### 为什么不能拆成两条
        // OpenAI 多模态协议里，`content` 数组的各个 part 属于同一次发言。
        // 拆成「一条文本 + 一条图片」会变成两次发言，模型会把它们当成
        // 用户先后说的两句话 —— 模型会回答「你发的图我还没看到」
        // 或者只回应文字部分。
        //
        // ### 为什么用 base64 而不是 URL
        // 图片来自资源柜，就在本机 —— 没有可让服务端拉取的公网地址。
        // `data:` URL 是唯一能让远端模型看到本机图片的方式。
        if (visionImages.isNotEmpty()) {
            // **两个通道一起发**：`inputImage`（历史协议位）与 `inputImages`
            // （聊天附件/PDF 渲染页）合并成同一条多模态消息。
            // 只发单数位是这段装配曾经的漏洞：附件算进了 `visionImages`，
            // 却从未参与发送 —— 模型看不到用户发的任何图，而 `hasImages`
            // 仍为 true，视觉降级还会被无谓触发。
            addMultimodalUser(
                this,
                request.inputText?.takeIf { it.isNotBlank() },
                visionImages,
            )
        }
    }
}

/**
 * 追加一条「内容由多块组成」的 user 消息：文本 + 文档引用 + 图片。
 *
 * ### 为什么三者必须在同一条消息里
 * OpenAI 多模态协议里，`content` 数组的各个 part 属于**同一次发言**。
 * 拆成「一条文本 + 一条图片」会让模型以为用户分两次说话，
 * 表现就是回答「你发的图我还没看到」。
 *
 * ### 文档用 file_id 而不是内容
 * 支持文件直传的服务（DeepSeek）只接受已经上传解析过的 `file_id`，
 * 请求里带文件内容会被拒。上传发生在发送时，见 `ChatService.uploadDocuments`。
 */
private fun addUserContentParts(
    sink: JsonArrayBuilder,
    text: String?,
    images: List<ToolImage> = emptyList(),
    fileIds: List<String> = emptyList(),
) {
    sink.add(
        buildJsonObject {
            put("role", JsonPrimitive("user"))
            put(
                "content",
                buildJsonArray {
                    if (!text.isNullOrBlank()) {
                        add(
                            buildJsonObject {
                                put("type", JsonPrimitive("text"))
                                put("text", JsonPrimitive(text))
                            },
                        )
                    }
                    fileIds.forEach { id ->
                        add(
                            buildJsonObject {
                                put("type", JsonPrimitive("file"))
                                put("file", buildJsonObject { put("file_id", JsonPrimitive(id)) })
                            },
                        )
                    }
                    images.forEach { image ->
                        val dataUrl = "data:${image.mimeType};base64," + android.util.Base64.encodeToString(image.bytes, android.util.Base64.NO_WRAP)
                        add(
                            buildJsonObject {
                                put("type", JsonPrimitive("image_url"))
                                put(
                                    "image_url",
                                    buildJsonObject { put("url", JsonPrimitive(dataUrl)) },
                                )
                            },
                        )
                    }
                },
            )
        },
    )
}

/** 只带图片的多模态消息（工具取回的图片） */
private fun addMultimodalUser(
    sink: JsonArrayBuilder,
    text: String?,
    images: List<ToolImage>,
) {
    addUserContentParts(sink = sink, text = text, images = images)
}

/**
 * 是否该做「去掉图片」的降级重试。
 *
 * 三个条件缺一不可：请求确实带图、服务端明确拒绝（4xx）、且之前确实失败了。
 * 网络错误/超时/5xx 的 [lastRejected] 是 false，不会被误判成「模型不支持看图」。
 */
internal fun shouldRetryWithoutVision(
    last: AiResult,
    lastRejected: Boolean,
    request: AiRequest,
): Boolean = last !is AiResult.Success && lastRejected && request.hasImages
