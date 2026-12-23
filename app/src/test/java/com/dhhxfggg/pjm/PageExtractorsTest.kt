package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.PageExtractors
import com.dhhxfggg.pjm.domain.ai.search.PageFetch
import com.dhhxfggg.pjm.domain.ai.search.SearchAccess
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 服务方「按 URL 取正文」的纯编解码测试：请求体与鉴权头、2xx 正文解析、空正文 / 失败标志 → EMPTY。
 * 不发网络（联网请求由 PageFetcher 负责）。
 */
class PageExtractorsTest {
    private fun access(provider: SearchProvider) = SearchAccess(provider, "k")

    private fun bodyOf(
        provider: SearchProvider,
        target: String = "https://page.example/a",
    ): JsonObject {
        val req = PageExtractors.buildRequest(access(provider), target) ?: throw AssertionError("$provider 应支持提取")
        return Json.parseToJsonElement(req.body) as JsonObject
    }

    private fun failureOf(result: PageFetch): PageFetch.Failure {
        assertTrue("expected Failure, got " + result, result is PageFetch.Failure)
        return result as PageFetch.Failure
    }

    @Test
    fun onlyExtractProvidersBuildRequests() {
        for (p in SearchProvider.entries) {
            val req = PageExtractors.buildRequest(access(p), "https://page.example/a")
            assertEquals(p.name, p.supportsExtract, req != null)
        }
    }

    @Test
    fun deepSeekSendsUrlAndParsesContentTitle() {
        val req = PageExtractors.buildRequest(access(SearchProvider.DEEPSEEK), "https://page.example/a")!!
        assertEquals("https://api.deepseek.com/v1/tools/fetch", req.url)
        assertEquals(listOf("Authorization" to "Bearer k", "Content-Type" to "application/json; charset=utf-8"), req.headers)
        assertEquals("https://page.example/a", (bodyOf(SearchProvider.DEEPSEEK)["url"] as JsonPrimitive).content)
        val ok = PageExtractors.parse(access(SearchProvider.DEEPSEEK), """{"title":"标题","content":"正文"}""")
        assertEquals(PageFetch.Success("标题", "正文", SearchProvider.DEEPSEEK), ok)
        assertEquals(PageFetch.Failure.Reason.EMPTY, failureOf(PageExtractors.parse(access(SearchProvider.DEEPSEEK), """{"content":"   "}""")).reason)
        assertEquals(PageFetch.Failure.Reason.EMPTY, failureOf(PageExtractors.parse(access(SearchProvider.DEEPSEEK), "not-json")).reason)
    }

    @Test
    fun tavilySendsUrlsAndParsesRawContent() {
        val req = PageExtractors.buildRequest(access(SearchProvider.TAVILY), "https://page.example/a")!!
        assertEquals("https://api.tavily.com/extract", req.url)
        assertEquals(listOf("https://page.example/a"), (bodyOf(SearchProvider.TAVILY)["urls"] as JsonArray).map { (it as JsonPrimitive).content })
        val ok = PageExtractors.parse(access(SearchProvider.TAVILY), """{"results":[{"title":"T","raw_content":"# 正文"}]}""")
        assertEquals(PageFetch.Success("T", "# 正文", SearchProvider.TAVILY), ok)
    }

    @Test
    fun tavilyFailedResultKeepsErrorEvenWhenEmpty() {
        val withError = failureOf(PageExtractors.parse(access(SearchProvider.TAVILY), """{"results":[],"failed_results":[{"url":"https://page.example/a","error":"403 blocked"}]}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, withError.reason)
        assertEquals("403 blocked", withError.detail)
        val emptyError = failureOf(PageExtractors.parse(access(SearchProvider.TAVILY), """{"results":[{"raw_content":""}],"failed_results":[{"error":""}]}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, emptyError.reason)
        assertNull(emptyError.detail)
        val noResults = failureOf(PageExtractors.parse(access(SearchProvider.TAVILY), """{}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, noResults.reason)
        assertNull(noResults.detail)
    }

    @Test
    fun firecrawlScrapeSendsMarkdownFormatAndParsesData() {
        val req = PageExtractors.buildRequest(access(SearchProvider.FIRECRAWL), "https://page.example/a")!!
        assertEquals("https://api.firecrawl.dev/v2/scrape", req.url)
        assertEquals("Bearer k", req.headers.first { it.first == "Authorization" }.second)
        val body = bodyOf(SearchProvider.FIRECRAWL)
        assertEquals("https://page.example/a", (body["url"] as JsonPrimitive).content)
        assertEquals(listOf("markdown"), (body["formats"] as JsonArray).map { (it as JsonPrimitive).content })
        val ok =
            PageExtractors.parse(
                access(SearchProvider.FIRECRAWL),
                """{"success":true,"data":{"markdown":"# Markdown 正文","metadata":{"title":"页面标题"}}}""",
            )
        assertEquals(PageFetch.Success("页面标题", "# Markdown 正文", SearchProvider.FIRECRAWL), ok)
    }

    @Test
    fun firecrawlFallsBackToContentWhenMarkdownMissing() {
        val ok =
            PageExtractors.parse(
                access(SearchProvider.FIRECRAWL),
                """{"success":true,"data":{"content":"旧字段正文","metadata":{"title":"旧标题"}}}""",
            )
        assertEquals(PageFetch.Success("旧标题", "旧字段正文", SearchProvider.FIRECRAWL), ok)
    }

    @Test
    fun firecrawlFailureFlagBlankOrMissingDataIsEmptyWithErrorDetail() {
        val flag = failureOf(PageExtractors.parse(access(SearchProvider.FIRECRAWL), """{"success":false,"error":"blocked by site","data":{"markdown":"x"}}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, flag.reason)
        assertEquals("blocked by site", flag.detail)
        val blank = failureOf(PageExtractors.parse(access(SearchProvider.FIRECRAWL), """{"success":true,"data":{"markdown":"   ","content":""},"error":"empty render"}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, blank.reason)
        assertEquals("empty render", blank.detail)
        val noData = failureOf(PageExtractors.parse(access(SearchProvider.FIRECRAWL), """{"success":true}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, noData.reason)
        assertNull(noData.detail)
        assertTrue(PageExtractors.parse(access(SearchProvider.FIRECRAWL), "<html>") is PageFetch.Failure)
    }

    @Test
    fun exaSendsUrlsAndTextLimitWithApiKeyHeaderAndParsesContents() {
        val req = PageExtractors.buildRequest(access(SearchProvider.EXA), "https://page.example/a")!!
        assertEquals("https://api.exa.ai/contents", req.url)
        assertEquals("k", req.headers.first { it.first == "x-api-key" }.second)
        assertTrue(req.headers.none { it.first == "Authorization" })
        val body = bodyOf(SearchProvider.EXA)
        assertEquals(listOf("https://page.example/a"), (body["urls"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(20000, ((body["text"] as JsonObject)["maxCharacters"] as JsonPrimitive).content.toInt())
        val ok = PageExtractors.parse(access(SearchProvider.EXA), """{"results":[{"title":"E","text":"Exa 正文"}]}""")
        assertEquals(PageFetch.Success("E", "Exa 正文", SearchProvider.EXA), ok)
    }

    @Test
    fun exaBlankOrMissingTextIsEmptyWithStatusDetail() {
        val status = failureOf(PageExtractors.parse(access(SearchProvider.EXA), """{"results":[{"title":"E","text":"  "}],"statuses":[{"id":"https://page.example/a","status":"failed","error":"CRAWL_NOT_FOUND"}]}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, status.reason)
        assertEquals("failed: CRAWL_NOT_FOUND", status.detail)
        val onlyStatus = failureOf(PageExtractors.parse(access(SearchProvider.EXA), """{"statuses":[{"status":"timeout"}]}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, onlyStatus.reason)
        assertEquals("timeout", onlyStatus.detail)
        val noStatus = failureOf(PageExtractors.parse(access(SearchProvider.EXA), """{"results":[]}"""))
        assertEquals(PageFetch.Failure.Reason.EMPTY, noStatus.reason)
        assertNull(noStatus.detail)
    }
}
