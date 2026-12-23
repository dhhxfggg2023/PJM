package com.dhhxfggg.pjm.domain.ai.search

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** 一次正文提取请求的报文（纯数据） */
data class ExtractRequest(
    val url: String,
    val headers: List<Pair<String, String>>,
    val body: String,
)

/**
 * 服务方「按 URL 取正文」的纯编解码：每家请求体与响应解析各自独立。
 *
 * 只处理 supportsExtract 的服务（DeepSeek / Tavily / Firecrawl / Exa）。
 * 响应 2xx 但正文为空 / 失败标志 → [PageFetch.Failure.Reason.EMPTY]（带上服务方原因）；
 * HTTP 错误由 [PageFetcher] 统一映射为 HTTP，网络异常映射为 NETWORK。
 */
internal object PageExtractors {
    const val CONTENT_TYPE_JSON = "application/json; charset=utf-8"

    fun supports(provider: SearchProvider): Boolean = provider.supportsExtract

    /** 构造请求；只搜索的服务返回 null */
    fun buildRequest(
        access: SearchAccess,
        target: String,
    ): ExtractRequest? {
        val url = access.fetchUrl ?: return null
        return when (access.provider) {
            SearchProvider.DEEPSEEK -> {
                val body = buildJsonObject { put("url", JsonPrimitive(target)) }.toString()
                ExtractRequest(url, bearerHeaders(access.apiKey), body)
            }
            SearchProvider.TAVILY -> {
                val body = buildJsonObject { put("urls", JsonArray(listOf(JsonPrimitive(target)))) }.toString()
                ExtractRequest(url, bearerHeaders(access.apiKey), body)
            }
            SearchProvider.FIRECRAWL -> {
                val body =
                    buildJsonObject {
                        put("url", JsonPrimitive(target))
                        put("formats", JsonArray(listOf(JsonPrimitive("markdown"))))
                    }.toString()
                ExtractRequest(url, bearerHeaders(access.apiKey), body)
            }
            SearchProvider.EXA -> {
                val body =
                    buildJsonObject {
                        put("urls", JsonArray(listOf(JsonPrimitive(target))))
                        put("text", buildJsonObject { put("maxCharacters", JsonPrimitive(EXA_MAX_CHARS)) })
                    }.toString()
                ExtractRequest(url, listOf("x-api-key" to access.apiKey, "Content-Type" to CONTENT_TYPE_JSON), body)
            }
            else -> null
        }
    }

    /**
     * 解析 2xx 响应体。正文为空时返回 EMPTY，并尽量带上服务方给的原因：
     *  - Tavily：failed_results[0].error（可能为空串）
     *  - Firecrawl：顶层 error（或 success=false 时的提示）
     *  - Exa：statuses[0].status / error
     */
    fun parse(
        access: SearchAccess,
        text: String,
    ): PageFetch {
        val provider = access.provider
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        return when (provider) {
            SearchProvider.DEEPSEEK -> parseDeepSeek(root)
            SearchProvider.TAVILY -> parseTavily(root)
            SearchProvider.FIRECRAWL -> parseFirecrawl(root)
            SearchProvider.EXA -> parseExa(root)
            else -> PageFetch.Failure(PageFetch.Failure.Reason.EMPTY)
        }
    }

    private fun bearerHeaders(apiKey: String): List<Pair<String, String>> = listOf("Authorization" to "Bearer $apiKey", "Content-Type" to CONTENT_TYPE_JSON)

    private fun parseDeepSeek(root: JsonObject?): PageFetch {
        val content = root.rawString("content")
        return if (content.isBlank()) {
            // 成功码但正文为空，等价于「没读到东西」。当成成功返回空正文会让模型以为这页真的是空的。
            PageFetch.Failure(PageFetch.Failure.Reason.EMPTY, root.rawString("error").ifBlank { null })
        } else {
            PageFetch.Success(title = root.rawString("title"), content = content, provider = SearchProvider.DEEPSEEK)
        }
    }

    private fun parseTavily(root: JsonObject?): PageFetch {
        val first = (root?.get("results") as? JsonArray)?.firstOrNull() as? JsonObject
        val content = first.rawString("raw_content")
        if (first == null || content.isBlank()) {
            // 提取失败时正文为空，真正的原因在 failed_results 里（error 可能是空串）
            val failed = (root?.get("failed_results") as? JsonArray)?.firstOrNull() as? JsonObject
            val reason = failed.rawString("error").ifBlank { root.rawString("error") }
            return PageFetch.Failure(PageFetch.Failure.Reason.EMPTY, reason.ifBlank { null })
        }
        return PageFetch.Success(title = first.rawString("title"), content = content, provider = SearchProvider.TAVILY)
    }

    private fun parseFirecrawl(root: JsonObject?): PageFetch {
        val data = root?.get("data") as? JsonObject
        val success = (root?.get("success") as? JsonPrimitive)?.let { if (it.isString) it.content != "false" else it.content.toBooleanStrictOrNull() } ?: true
        val content = data.rawString("markdown").ifBlank { data.rawString("content") }
        if (!success || content.isBlank()) {
            val detail = root.rawString("error").ifBlank { data.rawString("error") }
            return PageFetch.Failure(PageFetch.Failure.Reason.EMPTY, detail.ifBlank { null })
        }
        val metadata = data?.get("metadata") as? JsonObject
        return PageFetch.Success(title = metadata.rawString("title"), content = content, provider = SearchProvider.FIRECRAWL)
    }

    private fun parseExa(root: JsonObject?): PageFetch {
        val first = (root?.get("results") as? JsonArray)?.firstOrNull() as? JsonObject
        val content = first.rawString("text")
        if (first == null || content.isBlank()) {
            val status = (root?.get("statuses") as? JsonArray)?.firstOrNull() as? JsonObject
            val detail =
                listOf(status.rawString("status"), status.rawString("error"))
                    .filter { it.isNotBlank() }
                    .joinToString(": ")
                    .ifBlank { root.rawString("error") }
            return PageFetch.Failure(PageFetch.Failure.Reason.EMPTY, detail.ifBlank { null })
        }
        return PageFetch.Success(title = first.rawString("title"), content = content, provider = SearchProvider.EXA)
    }

    /** 取对象里第一个非空字符串字段；非文本节点跳过 */
    internal fun JsonObject?.rawString(vararg keys: String): String {
        val obj = this ?: return ""
        keys.forEach { key ->
            val text = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (!text.isNullOrBlank()) return text
        }
        return ""
    }

    /** Exa 正文最大字符数 */
    private const val EXA_MAX_CHARS = 20_000
}
