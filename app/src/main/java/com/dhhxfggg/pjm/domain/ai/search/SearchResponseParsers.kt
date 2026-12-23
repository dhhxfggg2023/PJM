package com.dhhxfggg.pjm.domain.ai.search

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 各家搜索响应的纯解析函数（由 [SearchApi.parse] 分发）。
 * 结构对不上一律返回 [SearchParseResult.Failure]；单个字段缺失填空串，不因一条结果不完整而整次失败。
 */
internal object SearchResponseParsers {
    private const val UNPARSABLE = "搜索服务返回的内容无法解析（不是预期的 JSON 结构），请检查所选服务与 Key 是否匹配。"
    private const val UNPARSABLE_CUSTOM = "自定义搜索的响应无法解析：请检查响应里结果数组的路径（resultsPath）与字段路径是否与接口返回一致。"

    fun parse(
        provider: SearchProvider,
        root: JsonObject?,
        custom: CustomSearchConfig,
    ): SearchParseResult {
        if (root == null) return fail(provider)
        val items: List<SearchHit>? =
            when (provider) {
                SearchProvider.DEEPSEEK,
                SearchProvider.TAVILY,
                -> genericHits(root)
                SearchProvider.FIRECRAWL -> firecrawlHits(root)
                SearchProvider.EXA -> exaHits(root)
                SearchProvider.BRAVE -> braveHits(root)
                SearchProvider.BOCHA -> bochaHits(root)
                SearchProvider.SERPER -> serperHits(root)
                SearchProvider.SEARXNG -> searxngHits(root)
                SearchProvider.CUSTOM -> customHits(root, custom)
            }
        return items?.let { SearchParseResult.Success(it) } ?: fail(provider)
    }

    private fun fail(provider: SearchProvider): SearchParseResult.Failure = SearchParseResult.Failure(if (provider == SearchProvider.CUSTOM) UNPARSABLE_CUSTOM else UNPARSABLE)

    /** 通用读取：对象里第一个非空字符串字段；非文本节点跳过 */
    internal fun JsonObject.rawText(vararg keys: String): String {
        keys.forEach { key ->
            val text = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (!text.isNullOrBlank()) return text
        }
        return ""
    }

    /** 通用结果数组解析（DeepSeek / Tavily 既有行为：results 或 data） */
    private fun genericHits(root: JsonObject): List<SearchHit>? {
        val items = (root["results"] as? JsonArray) ?: (root["data"] as? JsonArray) ?: return null
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            SearchHit(title = obj.rawText("title"), url = obj.rawText("url"), snippet = obj.rawText("snippet", "content", "summary"))
        }
    }

    /** Firecrawl v2：data.web[]，兼容旧式顶层 web[]；title / url / description */
    private fun firecrawlHits(root: JsonObject): List<SearchHit>? {
        val web = ((root["data"] as? JsonObject)?.get("web") as? JsonArray) ?: (root["web"] as? JsonArray) ?: return null
        return web.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            SearchHit(title = obj.rawText("title"), url = obj.rawText("url"), snippet = obj.rawText("description"))
        }
    }

    /** Exa：results[]；摘要优先 highlights[] 第一个非空，其次 summary，再退回 text 前 400 字 */
    private fun exaHits(root: JsonObject): List<SearchHit>? {
        val items = root["results"] as? JsonArray ?: return null
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val highlights = (obj["highlights"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            val snippet =
                highlights?.firstOrNull { it.isNotBlank() }
                    ?: obj.rawText("summary").ifBlank { obj.rawText("text").take(400) }
            SearchHit(title = obj.rawText("title"), url = obj.rawText("url"), snippet = snippet)
        }
    }

    /** Brave：web.results[]；摘要 description，额外摘要 extra_snippets[] 附在正文后面 */
    private fun braveHits(root: JsonObject): List<SearchHit>? {
        val web = root["web"] as? JsonObject
        val items = web?.get("results") as? JsonArray ?: return null
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val extra =
                (obj["extra_snippets"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
            val snippet = (listOf(obj.rawText("description").trim()) + extra).filter { it.isNotEmpty() }.joinToString("\n")
            SearchHit(title = obj.rawText("title"), url = obj.rawText("url"), snippet = snippet)
        }
    }

    /** 博查：兼容 data.webPages.value[] 与顶层 webPages.value[]；name/url，摘要 snippet > summary > content */
    private fun bochaHits(root: JsonObject): List<SearchHit>? {
        val pages =
            ((root["data"] as? JsonObject)?.get("webPages") as? JsonObject)?.get("value") as? JsonArray
                ?: (root["webPages"] as? JsonObject)?.get("value") as? JsonArray
                ?: return null
        return pages.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            SearchHit(title = obj.rawText("name"), url = obj.rawText("url"), snippet = obj.rawText("snippet", "summary", "content"))
        }
    }

    /** Serper：organic[]；title / link / snippet */
    private fun serperHits(root: JsonObject): List<SearchHit>? {
        val items = root["organic"] as? JsonArray ?: return null
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            SearchHit(title = obj.rawText("title"), url = obj.rawText("link"), snippet = obj.rawText("snippet"))
        }
    }

    /** SearXNG：results[]；title / url / content（回退 snippet） */
    private fun searxngHits(root: JsonObject): List<SearchHit>? {
        val items = root["results"] as? JsonArray ?: return null
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            SearchHit(title = obj.rawText("title"), url = obj.rawText("url"), snippet = obj.rawText("content", "snippet"))
        }
    }

    /**
     * 自定义响应：resultsPath 必须解析到 JsonArray，否则解析失败（不当成空成功）。
     * 逐条按标题/链接/摘要路径取值，缺失为空串；**链接为空白的条目丢弃**。
     */
    private fun customHits(
        root: JsonObject,
        config: CustomSearchConfig,
    ): List<SearchHit>? {
        val array = CustomSearchProtocol.resolvePath(root, config.resultsPath.trim()) as? JsonArray ?: return null
        return array.mapNotNull { item ->
            val url = CustomSearchProtocol.textAt(item, config.urlPath).trim()
            if (url.isEmpty()) {
                null
            } else {
                SearchHit(
                    title = CustomSearchProtocol.textAt(item, config.titlePath).trim(),
                    url = url,
                    snippet = CustomSearchProtocol.textAt(item, config.snippetPath).trim(),
                )
            }
        }
    }
}
