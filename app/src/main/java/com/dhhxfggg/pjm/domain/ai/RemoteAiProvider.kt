package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
            val apiKey = config.apiKey
            val endpoint = config.baseUrl.trimEnd('/') + "/chat/completions"
            val body = buildRequestBody(config.model, request, toolsJson = toolsJson, reasoningEffort = config.reasoningEffort)

            try {
                // 建请求也放在 try 里：`Request.Builder().url(...)` 遇到非法地址
                // （用户手打错、或输入法把 http:// 转全角）会直接抛，
                // 而它在协程里抛出就是一次崩溃 —— 输错地址不该把 App 弄挂。
                val httpRequest =
                    Request
                        .Builder()
                        .url(endpoint)
                        .header("Content-Type", "application/json")
                        .apply {
                            // key 为空就不带这个头 —— 本地 Ollama 场景
                            if (apiKey.isNotEmpty()) header("Authorization", "Bearer " + apiKey)
                        }.post(body.toRequestBody(JSON_MEDIA_TYPE))
                        .build()

                client.newCall(httpRequest).execute().use { response ->
                    if (!response.isSuccessful) {
                        val detail =
                            runCatching { response.body?.string()?.take(300) }
                                .getOrNull()
                                .orEmpty()
                        return@withContext AiResult.Failed(
                            message =
                                "服务返回 " +
                                    response.code +
                                    (if (detail.isNotBlank()) "：" + detail else ""),
                        )
                    }
                    val raw = response.body?.string().orEmpty()
                    val calls = parseToolCalls(raw)
                    val text = parseNonStreaming(raw)
                    // 有工具提议时正文可能是空的：那是「模型要先查再答」，不是空响应。
                    if (calls.isEmpty() && text.isBlank()) {
                        return@withContext AiResult.Failed("服务返回了空内容")
                    }
                    // 非流式响应本来就在响应体里带 usage，直接读 —— 不需要 stream_options。
                    val usage =
                        runCatching {
                            parseUsage(Json.parseToJsonElement(raw).jsonObject["usage"] as? JsonObject)
                        }.getOrDefault(AiTokenUsage.NONE)
                    AiResult.Success(text, ID, toolCalls = calls, usage = usage)
                }
            } catch (e: Exception) {
                PjmLogger.e(TAG, "AI 调用失败", e)
                AiResult.Failed(message = e.message ?: e.javaClass.simpleName, cause = e)
            }
        }

    /**
     * 流式调用：逐块把增量文本回调给界面。
     *
     * 与 [generate] 分开而不是加参数：非流式路径不需要持有 SSE 连接，
     * 混在一起会让「关掉流式」变成运行时分支而不是两个明确入口。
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
            val apiKey = config.apiKey
            val endpoint = config.baseUrl.trimEnd('/') + "/chat/completions"
            val body = buildRequestBody(config.model, request, stream = true, toolsJson = toolsJson, reasoningEffort = config.reasoningEffort)
            // 建请求会在地址非法时抛（用户手打错、输入法转全角）。
            // 流式路径没有 try 兜着它 —— 一次错地址就是一次崩溃。
            val httpRequest =
                runCatching {
                    Request
                        .Builder()
                        .url(endpoint)
                        .header("Content-Type", "application/json")
                        .header("Accept", "text/event-stream")
                        .apply {
                            if (apiKey.isNotEmpty()) header("Authorization", "Bearer " + apiKey)
                        }.post(body.toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                }.getOrElse {
                    PjmLogger.e(TAG, "服务地址非法，无法发起请求", it)
                    return@withContext AiResult.Failed(
                        message = "服务地址不合法：" + (it.message ?: ""),
                        cause = it,
                    )
                }

            val collected = StringBuilder()
            // 推理过程单独累加：它是模型的内部草稿，
            // **不该**原样回喂给模型，也不该混进正文。
            val reasoning = StringBuilder()
            // 工具调用分片按 index 累加；用并发 map 是因为 SSE 回调在读写器线程上。
            val builders = ConcurrentHashMap<Int, ToolCallBuilder>()
            // token 用量。只能是**一个** chunk 带（流末尾那个），
            // 但用可变量接住比「读到了就存」简单，且能容忍个别网关多分发一次。
            val usage = AtomicReference(AiTokenUsage.NONE)

            // 整轮结束才发布工具提议：半帧的参数不能拿去执行。
            // 工具提议随 [AiResult.Success] 一起返回 —— 不再挂在 Provider 的可变状态上
            // （那是并发会话互相踩的来源）。
            fun finishCalls(): List<AiToolCall> =
                builders.entries
                    .sortedBy { it.key }
                    .map { it.value.toCall() }
                    .filter { it.name.isNotEmpty() }

            val outcome =
                suspendCancellableCoroutine { continuation ->
                    val listener =
                        object : EventSourceListener() {
                            override fun onOpen(
                                eventSource: EventSource,
                                response: Response,
                            ) {
                                if (!response.isSuccessful) {
                                    resumeOnce(continuation, AiResult.Failed("服务返回 " + response.code))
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
                                    resumeOnce(
                                        continuation,
                                        AiResult.Success(
                                            collected.toString(),
                                            ID,
                                            toolCalls = finishCalls(),
                                            reasoning = reasoning.takeIf { it.isNotEmpty() }?.toString(),
                                            usage = usage.get(),
                                        ),
                                    )
                                    return
                                }
                                val chunk = parseChunk(data)
                                // 用量必须**先**收下：带用量的 chunk 没有 choices，
                                // 也不会有正文/工具分片，走到下面任何一支都不会再处理它。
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
                                // 服务没发 [DONE] 就断开：已收到的内容仍然算结果
                                if (collected.isNotEmpty()) {
                                    resumeOnce(
                                        continuation,
                                        AiResult.Success(
                                            collected.toString(),
                                            ID,
                                            toolCalls = finishCalls(),
                                            reasoning = reasoning.takeIf { it.isNotEmpty() }?.toString(),
                                            usage = usage.get(),
                                        ),
                                    )
                                } else {
                                    resumeOnce(continuation, AiResult.Failed("连接已断开，未收到内容"))
                                }
                            }

                            override fun onFailure(
                                eventSource: EventSource,
                                t: Throwable?,
                                response: Response?,
                            ) {
                                if (collected.isNotEmpty()) {
                                    resumeOnce(
                                        continuation,
                                        AiResult.Success(
                                            collected.toString(),
                                            ID,
                                            toolCalls = finishCalls(),
                                            reasoning = reasoning.takeIf { it.isNotEmpty() }?.toString(),
                                            usage = usage.get(),
                                        ),
                                    )
                                } else {
                                    resumeOnce(
                                        continuation,
                                        AiResult.Failed(
                                            message = t?.message ?: "连接失败",
                                            cause = t,
                                        ),
                                    )
                                }
                            }
                        }
                    val factory = EventSources.createFactory(client)
                    val eventSource = factory.newEventSource(httpRequest, listener)
                    continuation.invokeOnCancellation { eventSource.cancel() }
                }
            // 工具提议随 [AiResult.Success] 一起返回（见 finishCalls）——
            // 不再挂在 Provider 的可变状态上。
            outcome
        }

    /**
     * 幂等地恢复协程。
     *
     * ### 为什么不能直接 `continuation.resume(...)`
     * okhttp-sse 的四个回调**不是互斥**的：
     * 服务端发完 `[DONE]` 后正常关闭连接 → `onEvent` 收到 `[DONE]` 恢复一次，
     * 紧接着 `onClosed` 又恢复一次。`Continuation.resume` 的第二次调用会抛
     * `IllegalStateException("Already resumed")`。
     *
     * 异常不会崩 App（okhttp 的 AsyncCall 会兜住并写进它的日志），
     * 但代价是**正常路径被异常路径掩盖**：第一次恢复的值本来是对的，
     * 第二次抛出的异常会让时序变得不确定，而且这异常在日志里完全看不出原因。
     *
     * `isActive` 判断「协程是否还没被恢复」：已被恢复或已取消时直接跳过。
     */
    private fun resumeOnce(
        continuation: CancellableContinuation<AiResult>,
        result: AiResult,
    ) {
        if (continuation.isActive) {
            continuation.resume(result)
        }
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
     * LM Studio / Ollama 的兼容层都认顶层；AstrBot 之所以包一层
     * `extra_body`，是因为它要统一对接 20 多家厂商的私有字段，
     * 本项目只对 OpenAI 兼容协议，没有那层必要。
     */
    private fun buildRequestBody(
        model: String,
        request: AiRequest,
        stream: Boolean = false,
        toolsJson: String? = null,
        reasoningEffort: AiReasoningEffort? = null,
    ): String {
        val payload =
            buildJsonObject {
                put("model", JsonPrimitive(model))
                put("messages", buildMessages(request))
                put("max_tokens", JsonPrimitive(request.maxOutputChars / 4))
                if (stream) {
                    put("stream", JsonPrimitive(true))
                    // 让服务端在**最后一个 chunk** 里带回 token 用量。
                    //
                    // OpenAI 兼容协议下，流式响应默认**不**包含 usage（只有非流式才有），
                    // 必须显式声明 `stream_options.include_usage = true`；
                    // 声明后最后一个 chunk 的 choices 是空数组、但带 usage 字段。
                    // 不支持的网关会直接忽略这个参数 —— 忽略的代价只是「没有统计」，
                    // 不会报错，所以可以无条件带上。
                    put(
                        "stream_options",
                        buildJsonObject { put("include_usage", JsonPrimitive(true)) },
                    )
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
            // usage 必须放在最前面解析：带用量的 chunk 没有 choices。
            val usage = parseUsage(root["usage"] as? JsonObject)
            // 四个提前返回都用**具名参数**：`Chunk` 的前两个参数（content / toolCalls）
            // 没有默认值，只给 usage 会编译不过 —— 这里要的是「其他字段都是空」。
            val emptyWithUsage = { Chunk(content = "", toolCalls = emptyList(), usage = usage) }
            val choices = root["choices"]?.jsonArray ?: return@runCatching emptyWithUsage()
            val first = choices.firstOrNull()?.jsonObject ?: return@runCatching emptyWithUsage()
            val delta = first["delta"]?.jsonObject ?: return@runCatching emptyWithUsage()
            val content = delta["content"]?.jsonPrimitive?.content.orEmpty()
            // 推理过程：各家字段名不同（reasoning_content / reasoning），
            // 都收。取不到就是空，不影响正文。
            val reasoning =
                delta["reasoning_content"]?.jsonPrimitive?.content
                    ?: delta["reasoning"]?.jsonPrimitive?.content
                    ?: ""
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
            Chunk(content, calls, reasoning, usage)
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

        /** 请求体是 JSON */
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val TAG = "RemoteAiProvider"
        private const val DONE_MARKER = "[DONE]"
    }
}

/**
 * 把 [AiRequest] 装配成 OpenAI 协议的 `messages` 数组。
 *
 * ### 工具结果**必须**配一条声明了 tool_calls 的 assistant 消息
 * OpenAI 协议规定：`role=tool` 的消息只能作为对**上一条 assistant
 * 消息里某个 tool_calls 条目**的回答。少了那条 assistant 消息，
 * 网关不报错、而是**静默丢掉这条 tool 消息** —— 实测模型因此完全看不到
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
internal fun buildMessages(request: AiRequest): JsonArray {
    // 连续工具消息的缓冲：(tool_call_id, 工具名, 正文)
    val pending = mutableListOf<Triple<String, String, String>>()

    // 把攒着的工具段整体冲进 sink。
    //
    // 参数类型是 JsonArrayBuilder 而不是 JsonArray：这一组消息要**按序拼进**
    // 正在构造的数组里，不是拼成一个独立数组再合并。
    fun flushTools(sink: kotlinx.serialization.json.JsonArrayBuilder) {
        if (pending.isEmpty()) return
        // 1. 先把「声明了这些调用的 assistant」补出来
        sink.add(
            buildJsonObject {
                put("role", JsonPrimitive("assistant"))
                // 只调工具、还没有正文 —— 空串而不是 null，
                // 部分网关对 null content 的容忍度不一致。
                put("content", JsonPrimitive(""))
                put(
                    "tool_calls",
                    buildJsonArray {
                        pending.forEach { (callId, toolName, _) ->
                            add(
                                buildJsonObject {
                                    put("id", JsonPrimitive(callId))
                                    put("type", JsonPrimitive("function"))
                                    put(
                                        "function",
                                        buildJsonObject {
                                            // 名字必须和 tool 消息背后的工具一致，
                                            // 否则网关会判成无效请求。
                                            put("name", JsonPrimitive(toolName))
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
        pending.forEach { (callId, _, content) ->
            sink.add(
                buildJsonObject {
                    put("role", JsonPrimitive("tool"))
                    put("content", JsonPrimitive(content))
                    put("tool_call_id", JsonPrimitive(callId))
                },
            )
        }
        pending.clear()
    }

    return buildJsonArray {
        add(
            buildJsonObject {
                put("role", JsonPrimitive("system"))
                put("content", JsonPrimitive(request.prompt))
            },
        )
        request.history.forEach { message ->
            val callId = message.toolCallId?.takeIf { it.isNotBlank() }
            if (message.isToolResult) {
                if (callId == null) {
                    // 没有调用标识的老数据无法配对：在配对上下文里它是无效消息，
                    // 发出去只会被网关拒（400）或被静默丢弃。降级成一段**明确的说明**
                    // 比悄悄丢掉更诚实 —— 模型知道这里曾有工具输出，只是读不到内容。
                    add(
                        buildJsonObject {
                            put("role", JsonPrimitive("assistant"))
                            put("content", JsonPrimitive("（此处有一条工具输出，但缺少调用标识，无法配对）"))
                        },
                    )
                } else {
                    pending.add(Triple(callId, message.toolName ?: "tool", message.content))
                }
                return@forEach
            }
            // 遇到非工具消息：先把攒着的工具段整体冲出去
            flushTools(this)
            add(
                buildJsonObject {
                    put("role", JsonPrimitive(message.role))
                    put("content", JsonPrimitive(message.content))
                },
            )
        }
        flushTools(this)
        request.inputText?.takeIf { it.isNotBlank() }?.let {
            add(
                buildJsonObject {
                    put("role", JsonPrimitive("user"))
                    put("content", JsonPrimitive(it))
                },
            )
        }
    }
}
