package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.CustomAuth
import com.dhhxfggg.pjm.domain.ai.search.CustomMethod
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchConfig
import com.dhhxfggg.pjm.domain.ai.search.SearchAccess
import com.dhhxfggg.pjm.domain.ai.search.SearchApi
import com.dhhxfggg.pjm.domain.ai.search.SearchHit
import com.dhhxfggg.pjm.domain.ai.search.SearchParseResult
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchRequestSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 搜索服务的纯编解码：每家请求构造（地址、方法、鉴权头、body）+ 响应解析（成功、空、坏结构、字段映射）。
 * 不打网络：WebSearchTool 只负责把这里产出的报文发出去。
 */
class SearchApiTest {
    private fun access(
        provider: SearchProvider,
        key: String = "k",
    ) = SearchAccess(provider, key)

    private fun success(
        access: SearchAccess,
        body: String,
    ): List<SearchHit> =
        when (val r = SearchApi.parse(access, body)) {
            is SearchParseResult.Success -> r.hits
            is SearchParseResult.Failure -> throw AssertionError("expected success, got " + r.reason)
        }

    private fun failure(
        access: SearchAccess,
        body: String,
    ): String =
        when (val r = SearchApi.parse(access, body)) {
            is SearchParseResult.Failure -> r.reason
            is SearchParseResult.Success -> throw AssertionError("expected failure, got " + r.hits)
        }

    private fun header(
        spec: SearchRequestSpec,
        name: String,
    ): String? = spec.headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    private fun JsonObject.str(key: String): String = (this[key] as JsonPrimitive).content

    private fun bodyOf(spec: SearchRequestSpec): JsonObject = Json.parseToJsonElement(spec.body!!) as JsonObject

    // ---------- 请求构造 ----------

    @Test
    fun deepSeekKeepsOriginalContract() {
        val spec = SearchApi.buildRequest(access(SearchProvider.DEEPSEEK, "dk"), "天空 颜色", 3)
        assertEquals("POST", spec.method)
        assertEquals("https://api.deepseek.com/v1/tools/search", spec.url)
        assertEquals("Bearer dk", header(spec, "Authorization"))
        assertEquals("application/json; charset=utf-8", header(spec, "Content-Type"))
        val body = bodyOf(spec)
        assertEquals("天空 颜色", body.str("query"))
        assertEquals(3, body.str("count").toInt())
        assertEquals("false", body.str("need_content"))
    }

    @Test
    fun tavilyKeepsOriginalContract() {
        val spec = SearchApi.buildRequest(access(SearchProvider.TAVILY, "tv"), "q", 4)
        assertEquals("POST", spec.method)
        assertEquals("https://api.tavily.com/search", spec.url)
        assertEquals("Bearer tv", header(spec, "Authorization"))
        val body = bodyOf(spec)
        assertEquals("q", body.str("query"))
        assertEquals(4, body.str("max_results").toInt())
        assertNull(body["api_key"])
    }

    @Test
    fun firecrawlSearchUsesV2WebSources() {
        val spec = SearchApi.buildRequest(access(SearchProvider.FIRECRAWL, "fc"), "q", 7)
        assertEquals("POST", spec.method)
        assertEquals("https://api.firecrawl.dev/v2/search", spec.url)
        assertEquals("Bearer fc", header(spec, "Authorization"))
        val body = bodyOf(spec)
        assertEquals("q", body.str("query"))
        assertEquals(7, body.str("limit").toInt())
        assertEquals(listOf("web"), (body["sources"] as JsonArray).map { (it as JsonPrimitive).content })
    }

    @Test
    fun exaSearchUsesApiKeyHeaderAndHighlightsRequest() {
        val spec = SearchApi.buildRequest(access(SearchProvider.EXA, "exa-key"), "q", 6)
        assertEquals("POST", spec.method)
        assertEquals("https://api.exa.ai/search", spec.url)
        assertEquals("exa-key", header(spec, "x-api-key"))
        assertNull(header(spec, "Authorization"))
        val body = bodyOf(spec)
        assertEquals("q", body.str("query"))
        assertEquals(6, body.str("numResults").toInt())
        assertEquals("true", ((body["contents"] as JsonObject)["highlights"] as JsonPrimitive).content)
    }

    @Test
    fun braveUsesSubscriptionTokenAndAcceptHeader() {
        val spec = SearchApi.buildRequest(access(SearchProvider.BRAVE, "brave-key"), "q", 8)
        assertEquals("POST", spec.method)
        assertEquals("https://api.search.brave.com/res/v1/web/search", spec.url)
        assertEquals("brave-key", header(spec, "X-Subscription-Token"))
        assertEquals("application/json", header(spec, "Accept"))
        assertNull(header(spec, "Authorization"))
        val body = bodyOf(spec)
        assertEquals("q", body.str("q"))
        assertEquals(8, body.str("count").toInt())
        assertEquals("false", body.str("text_decorations"))
    }

    @Test
    fun bochaUsesBearerAndSummaryFlag() {
        val spec = SearchApi.buildRequest(access(SearchProvider.BOCHA, "bo-key"), "q", 9)
        assertEquals("POST", spec.method)
        assertEquals("https://api.bocha.cn/v1/web-search", spec.url)
        assertEquals("Bearer bo-key", header(spec, "Authorization"))
        val body = bodyOf(spec)
        assertEquals("q", body.str("query"))
        assertEquals(9, body.str("count").toInt())
        assertEquals("true", body.str("summary"))
    }

    @Test
    fun serperUsesApiKeyHeaderAndGoogleEndpoint() {
        val spec = SearchApi.buildRequest(access(SearchProvider.SERPER, "serper-key"), "q", 2)
        assertEquals("POST", spec.method)
        assertEquals("https://google.serper.dev/search", spec.url)
        assertEquals("serper-key", header(spec, "X-API-KEY"))
        assertNull(header(spec, "Authorization"))
        val body = bodyOf(spec)
        assertEquals("q", body.str("q"))
        assertEquals(2, body.str("num").toInt())
    }

    @Test
    fun searxngUsesGetWithEncodedQueryAndOptionalBearer() {
        val withToken = SearchAccess(SearchProvider.SEARXNG, "token", endpoint = "https://searx.example.com/prefix/")
        val spec = SearchApi.buildRequest(withToken, "a b&c", 5)
        assertEquals("GET", spec.method)
        assertNull(spec.body)
        assertEquals("application/json", header(spec, "Accept"))
        assertEquals("Bearer token", header(spec, "Authorization"))
        assertEquals("https://searx.example.com/prefix/search?q=a%20b%26c&format=json", spec.url)
        val noToken = SearchApi.buildRequest(SearchAccess(SearchProvider.SEARXNG, "", endpoint = "https://searx.example.com"), "q", 5)
        assertNull(header(noToken, "Authorization"))
        assertEquals("https://searx.example.com/search?q=q&format=json", noToken.url)
    }

    @Test
    fun customPostDefaultsUseBearerAndJsonBody() {
        val spec = SearchApi.buildRequest(access(SearchProvider.CUSTOM, "ck").copy(endpoint = "https://api.example.com/search"), "q", 5)
        assertEquals("POST", spec.method)
        assertEquals("https://api.example.com/search", spec.url)
        assertEquals("Bearer ck", header(spec, "Authorization"))
        assertEquals("application/json; charset=utf-8", header(spec, "Content-Type"))
        val body = bodyOf(spec)
        assertEquals("q", body.str("query"))
        assertEquals(5, body.str("count").toInt())
    }

    @Test
    fun customAuthHeadersMapByTypeAndOnlyWhenKeyPresent() {
        val cases =
            listOf(
                Triple(CustomAuth.BEARER, "Authorization", "Bearer ck"),
                Triple(CustomAuth.X_API_KEY, "X-API-KEY", "ck"),
                Triple(CustomAuth.X_SUBSCRIPTION_TOKEN, "X-Subscription-Token", "ck"),
            )
        for ((auth, headerName, expected) in cases) {
            val cfg = CustomSearchConfig(auth = auth)
            val spec = SearchApi.buildRequest(SearchAccess(SearchProvider.CUSTOM, "ck", endpoint = "https://api.example.com/search", custom = cfg), "q", 3)
            assertEquals(expected, header(spec, headerName))
            val keyless = SearchApi.buildRequest(SearchAccess(SearchProvider.CUSTOM, "", endpoint = "https://api.example.com/search", custom = cfg), "q", 3)
            assertNull("auth=" + auth + " 无 Key 时不能发空鉴权头", header(keyless, headerName))
        }
        val none = CustomSearchConfig(auth = CustomAuth.NONE)
        val noAuthSpec = SearchApi.buildRequest(SearchAccess(SearchProvider.CUSTOM, "ck", endpoint = "https://api.example.com/search", custom = none), "q", 3)
        assertNull(header(noAuthSpec, "Authorization"))
        assertNull(header(noAuthSpec, "X-API-KEY"))
    }

    @Test
    fun customGetHasNoBodyAndSubstitutesUrl() {
        val cfg = CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET, bodyTemplate = "ignored")
        val access = SearchAccess(SearchProvider.CUSTOM, "", endpoint = "https://api.example.com/s?q={{query}}&n={{count}}", custom = cfg)
        val spec = SearchApi.buildRequest(access, "a b/c&d", 6)
        assertEquals("GET", spec.method)
        assertNull(spec.body)
        assertEquals("https://api.example.com/s?q=a%20b%2Fc%26d&n=6", spec.url)
        assertNull(header(spec, "Content-Type"))
    }

    // ---------- 响应解析 ----------

    @Test
    fun deepSeekAndTavilyParseResultsWithGenericFields() {
        assertEquals(
            listOf(SearchHit("标题", "https://a.example", "摘要")),
            success(access(SearchProvider.DEEPSEEK), """{"results":[{"title":"标题","url":"https://a.example","snippet":"摘要"}]}"""),
        )
        assertEquals(
            listOf(SearchHit("T", "https://b.example", "sum")),
            success(access(SearchProvider.TAVILY), """{"results":[{"title":"T","url":"https://b.example","summary":"sum"}]}"""),
        )
        assertEquals(emptyList<SearchHit>(), success(access(SearchProvider.TAVILY), """{"results":[],"failed_results":[]}"""))
        assertEquals(1, success(access(SearchProvider.TAVILY), """{"data":[{"title":"x","url":"https://x.example","content":"c"}]}""").size)
    }

    @Test
    fun malformedOrMissingResultsArrayIsFailureNotEmpty() {
        for (p in SearchProvider.entries) {
            val a = access(p, "k").copy(endpoint = "https://a.example/?q={{query}}")
            assertTrue("$p 坏 JSON 必须失败", failure(a, "not json").isNotBlank())
            assertTrue("$p JSON 数组不是对象必须失败", failure(a, "[]").isNotBlank())
        }
        assertTrue(failure(access(SearchProvider.DEEPSEEK), """{"oops":1}""").contains("无法解析"))
        assertTrue(failure(access(SearchProvider.TAVILY), """{"error":"nope"}""").contains("无法解析"))
        assertTrue(failure(access(SearchProvider.SEARXNG), """{"results":"bad"}""").contains("无法解析"))
        assertTrue(failure(access(SearchProvider.SERPER), """{"organic":{}}""").contains("无法解析"))
        assertTrue(failure(access(SearchProvider.FIRECRAWL), """{"success":true,"data":{}}""").contains("无法解析"))
        assertTrue(failure(access(SearchProvider.EXA), """{"requestId":"x"}""").contains("无法解析"))
        assertTrue(failure(access(SearchProvider.BRAVE), """{"results":[]}""").contains("无法解析"))
        assertTrue(failure(access(SearchProvider.BOCHA), """{"data":{}}""").contains("无法解析"))
    }

    @Test
    fun firecrawlParsesDataWebAndTopLevelFallback() {
        val dataWeb = """{"success":true,"data":{"web":[{"title":"FW","url":"https://fw.example","description":"fd"}]}}"""
        assertEquals(listOf(SearchHit("FW", "https://fw.example", "fd")), success(access(SearchProvider.FIRECRAWL), dataWeb))
        val topWeb = """{"web":[{"title":"TW","url":"https://tw.example","description":"td"}]}"""
        assertEquals("TW", success(access(SearchProvider.FIRECRAWL), topWeb).single().title)
        assertEquals(emptyList<SearchHit>(), success(access(SearchProvider.FIRECRAWL), """{"success":true,"data":{"web":[]}}"""))
    }

    @Test
    fun exaHighlightsTakePriorityOverSummaryAndText() {
        val body =
            """
            {"results":[
              {"title":"A","url":"https://a.example","highlights":["","第一段高亮","第二段"],"summary":"S","text":"T"},
              {"title":"B","url":"https://b.example","highlights":[],"summary":"摘要S","text":"长文本T"},
              {"title":"C","url":"https://c.example","text":"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"},
              {"title":"D","url":"https://d.example"}
            ]}
            """.trimIndent()
        val hits = success(access(SearchProvider.EXA), body)
        assertEquals(4, hits.size)
        assertEquals("第一段高亮", hits[0].snippet)
        assertEquals("摘要S", hits[1].snippet)
        assertEquals(400, hits[2].snippet.length)
        assertEquals("", hits[3].snippet)
    }

    @Test
    fun braveMergesDescriptionAndExtraSnippets() {
        val body =
            """
            {"web":{"results":[
              {"title":"B1","url":"https://b1.example","description":"主摘要","extra_snippets":["补充一"," 补充二 ",""]},
              {"title":"B2","url":"https://b2.example","description":"只有主摘要"},
              {"title":"B3","url":"https://b3.example","extra_snippets":["仅补充"]}
            ]}}
            """.trimIndent()
        val hits = success(access(SearchProvider.BRAVE), body)
        assertEquals("主摘要\n补充一\n补充二", hits[0].snippet)
        assertEquals("只有主摘要", hits[1].snippet)
        assertEquals("仅补充", hits[2].snippet)
    }

    @Test
    fun bochaAcceptsBothWrappersAndSnippetPriority() {
        val wrapped =
            """
            {"data":{"webPages":{"value":[
              {"name":"N1","url":"https://n1.example","snippet":"片段","summary":"总结","content":"正文"},
              {"name":"N2","url":"https://n2.example","summary":"总结2","content":"正文2"},
              {"name":"N3","url":"https://n3.example","content":"正文3"}
            ]}}}
            """.trimIndent()
        val hits = success(access(SearchProvider.BOCHA), wrapped)
        assertEquals(listOf("片段", "总结2", "正文3"), hits.map { it.snippet })
        assertEquals("https://n1.example", hits[0].url)
        assertEquals("N1", hits[0].title)
        val top = """{"webPages":{"value":[{"name":"Top","url":"https://top.example","snippet":"S"}]}}"""
        assertEquals("Top", success(access(SearchProvider.BOCHA), top).single().title)
    }

    @Test
    fun serperMapsOrganicLinkToUrl() {
        val body = """{"organic":[{"title":"S1","link":"https://s1.example","snippet":"sn"}]}"""
        val hit = success(access(SearchProvider.SERPER), body).single()
        assertEquals("https://s1.example", hit.url)
        assertEquals("sn", hit.snippet)
    }

    @Test
    fun searxngPrefersContentOverSnippet() {
        val body =
            """
            {"results":[
              {"title":"X","url":"https://x.example","content":"正文摘要","snippet":"旧摘要"},
              {"title":"Y","url":"https://y.example","snippet":"只有旧摘要"}
            ]}
            """.trimIndent()
        val hits = success(access(SearchProvider.SEARXNG), body)
        assertEquals("正文摘要", hits[0].snippet)
        assertEquals("只有旧摘要", hits[1].snippet)
    }

    @Test
    fun searxng403ExplainsJsonFormatSetting() {
        val reason = SearchApi.httpFailureReason(SearchProvider.SEARXNG, 403, "Forbidden")
        assertTrue(reason.contains("HTTP 403"))
        assertTrue(reason.contains("settings.yml"))
        assertTrue(reason.contains("search.formats"))
        assertTrue(reason.contains("json"))
        val other = SearchApi.httpFailureReason(SearchProvider.BOCHA, 401, "unauthorized")
        assertTrue(other.contains("HTTP 401"))
        assertTrue(other.contains("unauthorized"))
        assertEquals("搜索服务返回 HTTP 500", SearchApi.httpFailureReason(SearchProvider.SERPER, 500, "   "))
    }

    @Test
    fun customResolvesDottedPathWithArrayIndexAndDropsBlankUrls() {
        val cfg =
            CustomSearchConfig(
                resultsPath = "data.0.web",
                titlePath = "meta.name",
                urlPath = "links.0.href",
                snippetPath = "desc",
            )
        val body =
            """
            {"data":[{"web":[
              {"meta":{"name":"内置"},"links":[{"href":"https://ok.example"}],"desc":"说明"},
              {"meta":{"name":"无链接"},"links":[{"href":"   "}]},
              {"meta":{"name":"缺链接字段"}},
              {"meta":{"name":"缺标题"},"links":[{"href":"https://ok2.example"}]},
              {"meta":{"name":"自己也缺标题"},"links":[{"href":"https://ok3.example"}],"desc":123}
            ]}]}
            """.trimIndent()
        val hits = success(SearchAccess(SearchProvider.CUSTOM, "", endpoint = "https://a.example", custom = cfg), body)
        assertEquals(listOf("内置", "缺标题", "自己也缺标题"), hits.map { it.title })
        assertEquals("https://ok.example", hits[0].url)
        assertEquals("说明", hits[0].snippet)
        assertEquals("https://ok2.example", hits[1].url)
        assertEquals("", hits[1].snippet)
        assertEquals("", hits[2].snippet) // 数字不是字符串，按缺失处理
        assertEquals("https://ok3.example", hits[2].url)
    }

    @Test
    fun customResultsPathMustBeArrayNotObjectOrMissing() {
        val cfg = CustomSearchConfig(resultsPath = "data.web")
        val a = SearchAccess(SearchProvider.CUSTOM, "", endpoint = "https://a.example", custom = cfg)
        assertEquals(1, success(a, """{"data":{"web":[{"title":"t","url":"https://x.example","snippet":"s"}]}}""").size)
        assertTrue(failure(a, """{"data":{"web":{"title":"t"}}}""").contains("resultsPath"))
        assertTrue(failure(a, """{"data":{}}""").contains("resultsPath"))
        assertEquals(emptyList<SearchHit>(), success(a, """{"data":{"web":[]}}"""))
        // resultsPath 指到非数组的原始值
        val countOnly = SearchAccess(SearchProvider.CUSTOM, "", endpoint = "https://a.example", custom = CustomSearchConfig(resultsPath = "count"))
        assertTrue(failure(countOnly, """{"count":2}""").contains("resultsPath"))
        // 坏 JSON 不能当空成功
        assertTrue(failure(a, "{").contains("resultsPath"))
    }
}
