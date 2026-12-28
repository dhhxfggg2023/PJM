package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 解析 OpenAI 兼容响应（非流式正文/工具提议与 SSE 分块）。
 *
 * 与 HTTP 传输和降级阶梯分离：解析规则只依赖 JSON 形状，可独立做协议回归。
 */
internal object RemoteAiResponseParser {
    private const val TAG = "RemoteAiProvider"

    /**
     * 非流式响应里的工具提议：取 choices[0].message.tool_calls。
     *
     * 若模型要调工具，content 可能是空的 —— 这时不能判成「空响应」。
     */
    fun parseToolCalls(body: String): List<AiToolCall> =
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
    fun parseNonStreaming(body: String): String =
        runCatching {
            val choices = Json.parseToJsonElement(body).jsonObject["choices"]?.jsonArray ?: return@runCatching ""
            val first = choices.firstOrNull()?.jsonObject ?: return@runCatching ""
            first["message"]
                ?.jsonObject
                ?.get("content")
                ?.takeIf { it !is JsonNull }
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
    fun parseChunk(data: String): Chunk =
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
            PjmLogger.w(TAG, "解析流式增量失败（坏块）", it)
            Chunk(content = "", toolCalls = emptyList(), malformed = true, malformedDetail = it.message?.take(120))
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
    fun parseUsage(usage: JsonObject?): AiTokenUsage {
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
    class ToolCallBuilder {
        var id: String = ""
        var name: String = ""
        val arguments: StringBuilder = StringBuilder()

        fun toCall(): AiToolCall = AiToolCall(id = id, name = name, arguments = arguments.toString())
    }

    /** 一块 SSE 数据的解析结果 */
    data class Chunk(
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
        /**
         * 分块本身损坏（非合法 JSON / 字段类型不符）。
         * 与正常心跳块（`choices:[]`）区分：调用方不应把持续坏块当成普通空增量无限等待。
         */
        val malformed: Boolean = false,
        val malformedDetail: String? = null,
    ) {
        companion object {
            val EMPTY = Chunk("", emptyList())
        }
    }

    /** 一块 SSE 数据里的工具调用分片 */
    data class ChunkToolCall(
        val index: Int,
        val id: String,
        val name: String,
        val argumentsDelta: String,
    )
}
