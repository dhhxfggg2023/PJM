package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.CustomAuth
import com.dhhxfggg.pjm.domain.ai.search.CustomIssue
import com.dhhxfggg.pjm.domain.ai.search.CustomMethod
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchConfig
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchProtocol
import com.dhhxfggg.pjm.domain.ai.search.SearchMissing
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自定义模板转义/注入安全、配置校验、可选性判定与换服务清理的纯逻辑测试 */
class SearchSettingsTest {
    private fun JsonObject.str(key: String): String = (this[key] as JsonPrimitive).content

    @Test
    fun postEscapesQuotesBackslashesNewlinesAndChinese() {
        val query = "他说：\"你好\"\\世界\n换行\t制表"
        val rendered = CustomSearchProtocol.renderBody(CustomSearchConfig.DEFAULT_BODY_TEMPLATE, query, 10, "key")
        val obj = Json.parseToJsonElement(rendered) as JsonObject
        assertEquals(query, obj.str("query"))
        assertEquals(10, obj.str("count").toInt())
    }

    @Test
    fun placeholderTextInsideValuesIsNotSubstitutedAgain() {
        val query = "literal {{count}} and {{apiKey}} and {{query}}"
        val body = CustomSearchProtocol.renderBody(CustomSearchConfig.DEFAULT_BODY_TEMPLATE, query, 7, "secret")
        val obj = Json.parseToJsonElement(body) as JsonObject
        assertEquals(query, obj.str("query"))
        assertFalse("apiKey 值未在模板引用时不能出现", body.contains("secret"))
        val url = CustomSearchProtocol.renderUrl("https://a.example/?q={{query}}&n={{count}}", query, 7, "secret")
        assertTrue(url.contains("literal%20%7B%7Bcount%7D%7D"))
        assertFalse("url 不能把值里的占位符二次替换成数字", url.contains("%207%20"))
        assertTrue("值本身编码后仍保留占位符字样", url.contains("%7B%7Bcount%7D%7D"))
        assertFalse(url.contains("secret"))
    }

    @Test
    fun apiKeyPlaceholderIsEscapedForPostAndEncodedForGet() {
        val key = "k\"a\\b"
        val body = CustomSearchProtocol.renderBody("""{"k":"{{apiKey}}"}""", "q", 1, key)
        assertEquals(key, (Json.parseToJsonElement(body) as JsonObject).str("k"))
        val url = CustomSearchProtocol.renderUrl("https://a.example/?key={{apiKey}}", "q", 1, key)
        assertEquals("https://a.example/?key=k%22a%5Cb", url)
    }

    @Test
    fun injectionAttemptCannotBreakJsonOrDuplicateKey() {
        val evil = "\"} ; DROP TABLE x -- {{count}} {{apiKey}}"
        val body = CustomSearchProtocol.renderBody("""{"query":"{{query}}","count":{{count}},"api_key":"{{apiKey}}"}""", evil, 3, "k")
        val obj = Json.parseToJsonElement(body) as JsonObject
        assertEquals(evil, obj.str("query"))
        assertEquals("k", obj.str("api_key"))
        assertEquals(3, obj.str("count").toInt())
        assertEquals(setOf("query", "count", "api_key"), obj.keys)
    }

    @Test
    fun customRequiresKeyWhenAuthSendsOrTemplateUsesApiKey() {
        assertFalse(CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET, bodyTemplate = "").requiresKey("https://a.example/?q={{query}}"))
        assertTrue(CustomSearchConfig(auth = CustomAuth.BEARER).requiresKey("https://a.example/search"))
        assertFalse(CustomSearchConfig(auth = CustomAuth.NONE).requiresKey("https://a.example/search"))
        assertTrue(CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET, bodyTemplate = "").requiresKey("https://a.example/?k={{apiKey}}&q={{query}}"))
        // POST 请求体引用 {{apiKey}} 时需要 Key；GET 不发送请求体，只看地址模板
        assertTrue(CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.POST, bodyTemplate = """{"k":"{{apiKey}}"}""").requiresKey("https://a.example/search"))
        assertFalse(CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET, bodyTemplate = """{"k":"{{apiKey}}"}""").requiresKey("https://a.example/?q={{query}}"))
    }

    @Test
    fun customIssuesNameTheBrokenItem() {
        val good = CustomSearchConfig()
        assertEquals(emptyList<CustomIssue>(), CustomSearchProtocol.issues(good, "https://a.example/search"))
        assertEquals(listOf(CustomIssue.URL_TEMPLATE_MISSING), CustomSearchProtocol.issues(good, "   "))
        assertEquals(listOf(CustomIssue.URL_TEMPLATE_INVALID), CustomSearchProtocol.issues(good, "not-a-url"))
        assertEquals(listOf(CustomIssue.URL_TEMPLATE_INVALID), CustomSearchProtocol.issues(good, "ftp://a.example/search"))
        assertEquals(listOf(CustomIssue.URL_TEMPLATE_INVALID), CustomSearchProtocol.issues(good, "https://a.example/{{unknown}}"))
        assertEquals(listOf(CustomIssue.BODY_TEMPLATE_INVALID_JSON), CustomSearchProtocol.issues(good.copy(bodyTemplate = "{"), "https://a.example/search"))
        assertEquals(listOf(CustomIssue.RESULTS_PATH_INVALID), CustomSearchProtocol.issues(good.copy(resultsPath = " "), "https://a.example/search"))
        assertEquals(listOf(CustomIssue.TITLE_PATH_INVALID), CustomSearchProtocol.issues(good.copy(titlePath = "a..b"), "https://a.example/search"))
        assertEquals(listOf(CustomIssue.URL_PATH_INVALID), CustomSearchProtocol.issues(good.copy(urlPath = ".url"), "https://a.example/search"))
        assertEquals(listOf(CustomIssue.SNIPPET_PATH_INVALID), CustomSearchProtocol.issues(good.copy(snippetPath = "a b"), "https://a.example/search"))
        // GET 不校验请求体模板
        assertEquals(emptyList<CustomIssue>(), CustomSearchProtocol.issues(good.copy(method = CustomMethod.GET, bodyTemplate = "{broken"), "https://a.example/q?q={{query}}"))
    }

    @Test
    fun dottedPathResolutionHandlesObjectsArraysAndBadSegments() {
        val root = Json.parseToJsonElement("""{"a":{"b":[10,{"c":"v"}]},"x":null}""")
        assertEquals("v", (CustomSearchProtocol.resolvePath(root, "a.b.1.c") as JsonPrimitive).content)
        assertEquals("10", (CustomSearchProtocol.resolvePath(root, "a.b.0") as JsonPrimitive).content)
        assertNull(CustomSearchProtocol.resolvePath(root, "a.b.-1"))
        assertNull(CustomSearchProtocol.resolvePath(root, "a.b.9"))
        assertNull(CustomSearchProtocol.resolvePath(root, "a.b.x"))
        assertNull(CustomSearchProtocol.resolvePath(root, "a..b"))
        assertNull(CustomSearchProtocol.resolvePath(root, "x.y"))
        assertEquals("", CustomSearchProtocol.textAt(root, "a.b.0")) // 数字不是文本字段
        assertEquals("v", CustomSearchProtocol.textAt(root, " a.b.1.c "))
    }

    @Test
    fun settingsMissingReasonsCoverEveryState() {
        assertEquals(SearchMissing.NO_PROVIDER, SearchSettings().missing)
        assertEquals(SearchMissing.NO_PROVIDER, SearchSettings(enabled = true, providerId = "gone").missing)
        assertEquals(SearchMissing.MISSING_KEY, SearchSettings(providerId = "tavily").missing)
        assertEquals(SearchMissing.MISSING_KEY, SearchSettings(providerId = "brave").missing)
        assertEquals(SearchMissing.MISSING_ENDPOINT, SearchSettings(providerId = "searxng").missing)
        assertEquals(SearchMissing.INVALID_ENDPOINT, SearchSettings(providerId = "searxng", endpoint = "searx.local").missing)
        assertNull(SearchSettings(providerId = "searxng", endpoint = "https://searx.example.com/").missing) // 无令牌也完整
        assertNull(SearchSettings(providerId = "searxng", endpoint = "https://searx.example.com/", apiKey = "tok").missing)
        assertEquals(SearchMissing.MISSING_ENDPOINT, SearchSettings(providerId = "custom").missing)
        assertEquals(SearchMissing.MISSING_KEY, SearchSettings(providerId = "custom", endpoint = "https://a.example/s").missing) // 默认 BEARER 需 Key
        assertNull(SearchSettings(providerId = "custom", endpoint = "https://a.example/s", apiKey = "k").missing)
        assertEquals(
            SearchMissing.MISSING_KEY,
            SearchSettings(providerId = "custom", endpoint = "https://a.example/s?q={{query}}&k={{apiKey}}", custom = CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET)).missing,
        )
        assertNull(
            SearchSettings(providerId = "custom", endpoint = "https://a.example/s?q={{query}}", custom = CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET, bodyTemplate = "")).missing,
        )
        assertEquals(SearchMissing.INVALID_CUSTOM, SearchSettings(providerId = "custom", endpoint = "https://a.example/s", apiKey = "k", custom = CustomSearchConfig(resultsPath = "")).missing)
        assertEquals(SearchMissing.INVALID_CUSTOM, SearchSettings(providerId = "custom", endpoint = "https://a.example/s", apiKey = "k", custom = CustomSearchConfig(bodyTemplate = "{")).missing)
        assertEquals(SearchMissing.INVALID_ENDPOINT, SearchSettings(providerId = "custom", endpoint = "ftp://a.example/s", apiKey = "k").missing)
        // DeepSeek 专用 Key 为空不算配置缺项（由 Resolver 判定能否复用对话 Key）
        assertNull(SearchSettings(providerId = "deepseek").missing)
    }

    @Test
    fun settingsUsabilityNeedsEnabledAndComplete() {
        assertFalse(SearchSettings(providerId = "tavily", apiKey = "k").isUsable)
        assertFalse(SearchSettings(enabled = true, providerId = "tavily").isUsable)
        assertTrue(SearchSettings(enabled = true, providerId = "tavily", apiKey = "k").isUsable)
        assertTrue(SearchSettings(enabled = true, providerId = "searxng", endpoint = "https://searx.example.com").isUsable)
        assertTrue(SearchSettings(enabled = true, providerId = "deepseek").isUsable)
        assertTrue(SearchSettings(enabled = true, providerId = "deepseek").reusesChatKey)
        assertFalse(SearchSettings(enabled = true, providerId = "deepseek", apiKey = "k").reusesChatKey)
        assertFalse(SearchSettings(enabled = true, providerId = "searxng", endpoint = "https://searx.example.com").reusesChatKey)
        assertFalse(SearchSettings(enabled = true, providerId = "custom", endpoint = "https://a.example/s", custom = CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET, bodyTemplate = "")).reusesChatKey)
        // 空白 Key 不算已填
        assertFalse(SearchSettings(enabled = true, providerId = "tavily", apiKey = "   ").isUsable)
    }

    @Test
    fun selectingProviderClearsKeyEndpointAndResetsCustom() {
        val dirty =
            SearchSettings(
                enabled = true,
                providerId = "custom",
                apiKey = "old-key",
                endpoint = "https://old.example/s",
                custom = CustomSearchConfig(auth = CustomAuth.X_API_KEY, method = CustomMethod.GET, bodyTemplate = "x", resultsPath = "data.items"),
            )
        val switched = dirty.selectProvider(SearchProvider.SEARXNG)
        assertEquals("searxng", switched.providerId)
        assertNull(switched.apiKey)
        assertNull(switched.endpoint)
        assertEquals(CustomSearchConfig(), switched.custom)
        assertTrue(switched.enabled) // 开关保留
        val again = switched.copy(apiKey = "t", endpoint = "https://searx.example.com").selectProvider(SearchProvider.BRAVE)
        assertEquals("brave", again.providerId)
        assertNull(again.apiKey)
        assertNull(again.endpoint)
        assertEquals(CustomSearchConfig(), again.custom)
    }

    @Test
    fun providerCatalogHasStableIdsCapabilitiesAndKeyPages() {
        assertEquals(
            listOf("deepseek", "tavily", "brave", "bocha", "firecrawl", "exa", "serper", "searxng", "custom"),
            SearchProvider.entries.map { it.id },
        )
        assertEquals(
            listOf("DeepSeek 官方搜索", "Tavily", "Brave Search", "博查 AI 搜索", "Firecrawl", "Exa", "Serper", "SearXNG", "Custom search"),
            SearchProvider.entries.map { it.title },
        )
        assertEquals(setOf(SearchProvider.DEEPSEEK, SearchProvider.TAVILY, SearchProvider.FIRECRAWL, SearchProvider.EXA), SearchProvider.entries.filter { it.supportsExtract }.toSet())
        assertEquals(setOf(SearchProvider.SEARXNG, SearchProvider.CUSTOM), SearchProvider.entries.filter { it.requiresEndpoint }.toSet())
        assertEquals(setOf(SearchProvider.DEEPSEEK, SearchProvider.SEARXNG), SearchProvider.entries.filter { it.keyOptional }.toSet())
        assertEquals(setOf(SearchProvider.DEEPSEEK), SearchProvider.entries.filter { it.sharesChatKey }.toSet())
        assertEquals(setOf(SearchProvider.DEEPSEEK, SearchProvider.SEARXNG, SearchProvider.CUSTOM), SearchProvider.entries.filter { !it.requiresOwnKey }.toSet())
        assertEquals(setOf(SearchProvider.SEARXNG, SearchProvider.CUSTOM), SearchProvider.entries.filter { it.keyUrl.isEmpty() }.toSet())
        for (p in SearchProvider.entries) {
            if (p.keyUrl.isNotEmpty()) assertTrue("$p keyUrl 必须是 https", p.keyUrl.startsWith("https://"))
            assertEquals(p, SearchProvider.byId(p.id))
        }
        assertNull(SearchProvider.byId(null))
        assertNull(SearchProvider.byId("unknown"))
    }
}
