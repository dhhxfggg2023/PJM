package com.dhhxfggg.pjm.domain.ai.search

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/** 一条搜索结果（未截断；截断由工具按字段上限做） */
data class SearchHit(
    val title: String,
    val url: String,
    val snippet: String,
)

/** 一次搜索请求的报文描述（纯数据，不依赖 OkHttp，便于单测逐家核对） */
data class SearchRequestSpec(
    val method: String,
    val url: String,
    val headers: List<Pair<String, String>>,
    val body: String?,
)

/** 搜索响应解析结果：要么命中项列表（可为空），要么给模型看的原因 */
sealed interface SearchParseResult {
    data class Success(
        val hits: List<SearchHit>,
    ) : SearchParseResult

    data class Failure(
        val reason: String,
    ) : SearchParseResult
}

/**
 * 各搜索服务的请求构造与响应解析（纯函数，不依赖 OkHttp）。
 *
 * 端点与参数以各家文档为准；解析按「结构对不上就报错、单字段缺失填空串」的原则：
 * 响应根本不是预期结构时必须报失败，不能当成「没搜到」让模型以为网上真的没有。
 */
object SearchApi {
    const val CONTENT_TYPE_JSON = "application/json; charset=utf-8"

    /** 按配置构造请求：URL、方法、鉴权头、JSON 请求体都在这里定齐 */
    fun buildRequest(
        access: SearchAccess,
        query: String,
        maxResults: Int,
    ): SearchRequestSpec =
        when (access.provider) {
            SearchProvider.DEEPSEEK -> postJson(access.searchUrl, bearer(access.apiKey), deepSeekBody(query, maxResults))
            SearchProvider.TAVILY -> postJson(access.searchUrl, bearer(access.apiKey), tavilyBody(query, maxResults))
            SearchProvider.FIRECRAWL -> postJson(access.searchUrl, bearer(access.apiKey), firecrawlBody(query, maxResults))
            SearchProvider.EXA -> postJson(access.searchUrl, exaHeaders(access.apiKey), exaBody(query, maxResults))
            SearchProvider.BRAVE -> {
                val headers = listOf("Accept" to "application/json") + ("X-Subscription-Token" to access.apiKey)
                postJson(access.searchUrl, headers, braveBody(query, maxResults))
            }
            SearchProvider.BOCHA -> postJson(access.searchUrl, bearer(access.apiKey), bochaBody(query, maxResults))
            SearchProvider.SERPER -> postJson(access.searchUrl, listOf("X-API-KEY" to access.apiKey), serperBody(query, maxResults))
            SearchProvider.SEARXNG -> searchXngRequest(access, query)
            SearchProvider.CUSTOM -> customRequest(access, query, maxResults)
        }

    /** 解析响应体；格式不对或结果数组缺失返回 [SearchParseResult.Failure] */
    fun parse(
        access: SearchAccess,
        body: String,
    ): SearchParseResult {
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        return SearchResponseParsers.parse(access.provider, root, access.custom)
    }

    /**
     * HTTP 非 2xx 时的原因：保留状态码与服务端原文片段（401/402/429 的原因就在里面）。
     * SearXNG 的 403 额外解释「实例需在 settings.yml 的 search.formats 中启用 json」。
     */
    fun httpFailureReason(
        provider: SearchProvider,
        code: Int,
        body: String,
    ): String {
        val detail = body.take(200).trim()
        val base = "搜索服务返回 HTTP $code" + if (detail.isEmpty()) "" else "：" + detail
        return if (provider == SearchProvider.SEARXNG && code == 403) {
            base + "（SearXNG 实例需在 settings.yml 的 search.formats 中启用 json；公共实例也可能限流或关闭 JSON）"
        } else {
            base
        }
    }

    private fun bearer(key: String): List<Pair<String, String>> = listOf("Authorization" to "Bearer $key")

    private fun postJson(
        url: String,
        headers: List<Pair<String, String>>,
        body: String,
    ): SearchRequestSpec =
        SearchRequestSpec(
            method = "POST",
            url = url,
            headers = headers + ("Content-Type" to CONTENT_TYPE_JSON),
            body = body,
        )

    private fun deepSeekBody(
        query: String,
        maxResults: Int,
    ): String =
        buildJsonObject {
            put("query", JsonPrimitive(query))
            put("count", JsonPrimitive(maxResults))
            // 搜索阶段只要摘要：正文留给 read_web_page 去取，否则返回体积不可控
            put("need_content", JsonPrimitive(false))
        }.toString()

    private fun tavilyBody(
        query: String,
        maxResults: Int,
    ): String =
        buildJsonObject {
            put("query", JsonPrimitive(query))
            put("max_results", JsonPrimitive(maxResults))
        }.toString()

    private fun firecrawlBody(
        query: String,
        maxResults: Int,
    ): String =
        buildJsonObject {
            put("query", JsonPrimitive(query))
            put("limit", JsonPrimitive(maxResults))
            put("sources", buildJsonArray { add(JsonPrimitive("web")) })
        }.toString()

    private fun exaHeaders(apiKey: String): List<Pair<String, String>> = listOf("x-api-key" to apiKey)

    private fun exaBody(
        query: String,
        maxResults: Int,
    ): String =
        buildJsonObject {
            put("query", JsonPrimitive(query))
            put("numResults", JsonPrimitive(maxResults))
            put("contents", buildJsonObject { put("highlights", JsonPrimitive(true)) })
        }.toString()

    private fun braveBody(
        query: String,
        maxResults: Int,
    ): String =
        buildJsonObject {
            put("q", JsonPrimitive(query))
            put("count", JsonPrimitive(maxResults))
            put("text_decorations", JsonPrimitive(false))
        }.toString()

    private fun bochaBody(
        query: String,
        maxResults: Int,
    ): String =
        buildJsonObject {
            put("query", JsonPrimitive(query))
            put("count", JsonPrimitive(maxResults))
            put("summary", JsonPrimitive(true))
        }.toString()

    private fun serperBody(
        query: String,
        maxResults: Int,
    ): String =
        buildJsonObject {
            put("q", JsonPrimitive(query))
            put("num", JsonPrimitive(maxResults))
        }.toString()

    private fun searchXngRequest(
        access: SearchAccess,
        query: String,
    ): SearchRequestSpec {
        val url = access.searchUrl + "?q=" + CustomSearchProtocol.urlEncode(query) + "&format=json"
        val headers =
            buildList {
                add("Accept" to "application/json")
                if (access.apiKey.isNotBlank()) add("Authorization" to "Bearer " + access.apiKey)
            }
        return SearchRequestSpec(method = "GET", url = url, headers = headers, body = null)
    }

    private fun customRequest(
        access: SearchAccess,
        query: String,
        maxResults: Int,
    ): SearchRequestSpec {
        val config = access.custom
        val url = CustomSearchProtocol.renderUrl(access.searchUrl, query, maxResults, access.apiKey)
        val headers = mutableListOf<Pair<String, String>>()
        if (access.apiKey.isNotBlank()) {
            when (config.auth) {
                CustomAuth.NONE -> Unit
                CustomAuth.BEARER -> headers += "Authorization" to "Bearer " + access.apiKey
                CustomAuth.X_API_KEY -> headers += "X-API-KEY" to access.apiKey
                CustomAuth.X_SUBSCRIPTION_TOKEN -> headers += "X-Subscription-Token" to access.apiKey
            }
        }
        return if (config.method == CustomMethod.POST) {
            headers += "Content-Type" to CONTENT_TYPE_JSON
            SearchRequestSpec("POST", url, headers, CustomSearchProtocol.renderBody(config.bodyTemplate, query, maxResults, access.apiKey))
        } else {
            SearchRequestSpec("GET", url, headers, null)
        }
    }
}
