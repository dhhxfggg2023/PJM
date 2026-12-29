package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.search.CustomAuth
import com.dhhxfggg.pjm.domain.ai.search.CustomMethod
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchConfig
import com.dhhxfggg.pjm.domain.ai.search.SearchAccess
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import com.dhhxfggg.pjm.domain.ai.search.deepSeekEndpoint
import com.dhhxfggg.pjm.domain.ai.search.isOfficialDeepSeekHost
import com.dhhxfggg.pjm.domain.ai.search.normalizeSearxngEndpoint
import com.dhhxfggg.pjm.domain.ai.search.resolveFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 搜索接口地址的拼装规则与 Resolver 的纯判定。
 *
 * DeepSeek 搜索可复用当前对话服务的 baseUrl 与 Key，所以地址来自用户填的
 * provider 地址（通常带 /v1，也有人误填到 /chat/completions）。拼错一级就是 404，
 * 而错误信息完全指不到这一层。其余服务的地址来自固定官方端点或用户填写的实例地址。
 */
class SearchAccessTest {
    private fun profile(
        id: String = "p1",
        baseUrl: String = "https://api.deepseek.com",
    ) = AiProviderProfile(id = id, name = "n", presetId = "deepseek", baseUrl = baseUrl, currentModelId = "m")

    @Test
    fun officialBaseIsUsedAsIs() {
        assertEquals(
            "https://api.deepseek.com/v1/tools/search",
            SearchAccess(SearchProvider.DEEPSEEK, "k").searchUrl,
        )
        assertEquals(
            "https://api.deepseek.com/v1/tools/fetch",
            SearchAccess(SearchProvider.DEEPSEEK, "k").fetchUrl,
        )
    }

    @Test
    fun proxyBaseKeepsItsPrefix() {
        val access = SearchAccess(SearchProvider.DEEPSEEK, "k", "https://gw.example/v1/")
        assertEquals("https://gw.example/v1/tools/search", access.searchUrl)
        assertEquals("https://gw.example/v1/tools/fetch", access.fetchUrl)
    }

    @Test
    fun fullChatUrlIsTrimmedBackToTheRoot() {
        // 用户把完整聊天地址填进服务地址时的容错
        assertEquals(
            "https://api.deepseek.com/v1/tools/search",
            deepSeekEndpoint("https://api.deepseek.com/v1/chat/completions", "tools/search"),
        )
    }

    @Test
    fun tavilyUsesItsOwnEndpoints() {
        val access = SearchAccess(SearchProvider.TAVILY, "k")
        assertEquals("https://api.tavily.com/search", access.searchUrl)
        assertEquals("https://api.tavily.com/extract", access.fetchUrl)
    }

    @Test
    fun extractProvidersHaveFixedSearchAndFetchUrls() {
        val expected =
            mapOf(
                SearchProvider.FIRECRAWL to ("https://api.firecrawl.dev/v2/search" to "https://api.firecrawl.dev/v2/scrape"),
                SearchProvider.EXA to ("https://api.exa.ai/search" to "https://api.exa.ai/contents"),
                SearchProvider.BRAVE to ("https://api.search.brave.com/res/v1/web/search" to null),
                SearchProvider.BOCHA to ("https://api.bocha.cn/v1/web-search" to null),
                SearchProvider.SERPER to ("https://google.serper.dev/search" to null),
            )
        for ((provider, urls) in expected) {
            val access = SearchAccess(provider, "k")
            assertEquals(provider.name, urls.first, access.searchUrl)
            assertEquals(provider.name, urls.second, access.fetchUrl)
        }
    }

    @Test
    fun onlyExtractProvidersHaveFetchUrl() {
        for (provider in SearchProvider.entries) {
            val access = SearchAccess(provider, "k", endpoint = "https://svc.example.com")
            assertEquals(provider.name, provider.supportsExtract, access.fetchUrl != null)
        }
    }

    @Test
    fun searxngAppendsSearchToNormalizedInstanceUrl() {
        assertEquals(
            "https://searx.example.com",
            normalizeSearxngEndpoint("  https://searx.example.com///  "),
        )
        assertEquals(
            "https://searx.example.com",
            normalizeSearxngEndpoint("https://searx.example.com"),
        )
        val root = SearchAccess(SearchProvider.SEARXNG, "", endpoint = "https://searx.example.com/")
        assertEquals("https://searx.example.com/search", root.searchUrl)
        assertNull(root.fetchUrl)
        val prefix = SearchAccess(SearchProvider.SEARXNG, "tok", endpoint = "https://example.com/sub/searx/")
        assertEquals("https://example.com/sub/searx/search", prefix.searchUrl)
        assertEquals("tok", prefix.apiKey)
    }

    @Test
    fun customSearchUrlIsEndpointTemplateAndNeverHasFetchUrl() {
        val cfg = CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET, bodyTemplate = "")
        val access = SearchAccess(SearchProvider.CUSTOM, "", endpoint = " https://api.example.com/s?q={{query}}&n={{count}} ", custom = cfg)
        assertEquals("https://api.example.com/s?q={{query}}&n={{count}}", access.searchUrl)
        assertEquals(cfg, access.custom)
        assertNull(access.fetchUrl)
    }

    // ---------- Resolver 纯逻辑 ----------

    @Test
    fun disabledOrUnknownProviderNeverResolves() {
        val usable = SearchSettings(enabled = true, providerId = "tavily", apiKey = "tk")
        assertNull(resolveFrom(usable.copy(enabled = false), null) { "chat" })
        assertNull(resolveFrom(usable.copy(providerId = null), null) { "chat" })
        assertNull(resolveFrom(usable.copy(providerId = "gone"), null) { "chat" })
    }

    @Test
    fun dedicatedKeyWinsForDeepSeekEvenWithOfficialProfile() {
        val settings = SearchSettings(enabled = true, providerId = "deepseek", apiKey = "dedicated")
        val access = resolveFrom(settings, profile()) { "chat-key" }
        assertEquals(SearchProvider.DEEPSEEK, access?.provider)
        assertEquals("dedicated", access?.apiKey)
        // 专用 Key 走官方地址，不复用网关地址
        assertEquals("https://api.deepseek.com/v1/tools/search", access?.searchUrl)
        assertEquals("https://api.deepseek.com/v1/tools/fetch", access?.fetchUrl)
    }

    @Test
    fun deepSeekReusesOnlyOfficialProfileKeyAndBaseUrl() {
        val settings = SearchSettings(enabled = true, providerId = "deepseek")
        val access = resolveFrom(settings, profile(baseUrl = "https://api.deepseek.com/")) { "chat-key" }
        assertEquals("chat-key", access?.apiKey)
        // 复用对话档案时保持既有行为：{profile.baseUrl 去尾斜杠}/tools/*，不擅自补 /v1
        assertEquals("https://api.deepseek.com/tools/search", access?.searchUrl)
        assertEquals("https://api.deepseek.com/tools/fetch", access?.fetchUrl)
        val versioned = resolveFrom(settings, profile(baseUrl = "https://api.deepseek.com/v1/")) { "chat-key" }
        assertEquals("https://api.deepseek.com/v1/tools/search", versioned?.searchUrl)
        // 官方子域名（解析后的 host 以 .api.deepseek.com 结尾）
        assertEquals("https://chat.api.deepseek.com/v1/tools/search", resolveFrom(settings, profile(baseUrl = "https://chat.api.deepseek.com/v1")) { "chat-key" }?.searchUrl)
        // 没有官方档案 / Key 空 / 非官方网关 / 伪造后缀 → 不可用
        assertNull(resolveFrom(settings, null) { "chat-key" })
        assertNull(resolveFrom(settings, profile()) { "" })
        assertNull(resolveFrom(settings, profile()) { null })
        assertNull(resolveFrom(settings, profile(baseUrl = "https://gw.example/v1")) { "chat-key" })
        assertNull(resolveFrom(settings, profile(baseUrl = "https://api.deepseek.com.evil.example")) { "chat-key" })
        assertFalse(isOfficialDeepSeekHost("https://evil.example/api.deepseek.com"))
        assertTrue(isOfficialDeepSeekHost("https://api.deepseek.com"))
        assertFalse(isOfficialDeepSeekHost("not a url"))
    }

    @Test
    fun ownKeyProvidersRequireDedicatedNonBlankKey() {
        for (provider in listOf(SearchProvider.TAVILY, SearchProvider.FIRECRAWL, SearchProvider.EXA, SearchProvider.BRAVE, SearchProvider.BOCHA, SearchProvider.SERPER)) {
            val base = SearchSettings(enabled = true, providerId = provider.id)
            assertNull("$provider 无 Key 不能解析", resolveFrom(base, profile()) { "chat-key" })
            assertNull("$provider 空白 Key 不能解析", resolveFrom(base.copy(apiKey = "  "), profile()) { "chat-key" })
            val access = resolveFrom(base.copy(apiKey = "own"), profile()) { "chat-key" }
            assertEquals(provider, access?.provider)
            assertEquals("own", access?.apiKey)
            assertNull(access?.deepSeekBaseUrl)
            // 对话服务不是官方 DeepSeek 也不影响自带 Key 的平台
            assertEquals("own", resolveFrom(base.copy(apiKey = "own"), null) { null }?.apiKey)
        }
    }

    @Test
    fun searxngNeedsOnlyValidHttpEndpointAndTokenIsOptional() {
        val keyless = SearchSettings(enabled = true, providerId = "searxng", endpoint = "https://searx.example.com/prefix/")
        val access = resolveFrom(keyless, null) { null }
        assertEquals(SearchProvider.SEARXNG, access?.provider)
        assertEquals("", access?.apiKey)
        assertEquals("https://searx.example.com/prefix/search", access?.searchUrl)
        assertNull(access?.fetchUrl)
        val withToken = resolveFrom(keyless.copy(apiKey = "tok"), null) { null }
        assertEquals("tok", withToken?.apiKey)
        assertNull(resolveFrom(keyless.copy(endpoint = null), null) { null })
        assertNull(resolveFrom(keyless.copy(endpoint = "searx.example.com"), null) { null })
        assertNull(resolveFrom(keyless.copy(endpoint = "ftp://searx.example.com"), null) { null })
        assertNull(resolveFrom(keyless.copy(enabled = false), null) { null })
    }

    @Test
    fun customValidatesKeyByAuthAndTemplates() {
        val endpoint = "https://api.example.com/search"
        val bearer = SearchSettings(enabled = true, providerId = "custom", endpoint = endpoint)
        assertNull("默认 Bearer 无 Key 不能解析", resolveFrom(bearer, null) { null })
        val ok = resolveFrom(bearer.copy(apiKey = "ck"), null) { null }
        assertEquals(SearchProvider.CUSTOM, ok?.provider)
        assertEquals("ck", ok?.apiKey)
        assertEquals(endpoint, ok?.searchUrl)
        assertEquals(CustomSearchConfig(), ok?.custom)
        assertNull(ok?.fetchUrl)
        // NONE + GET + 模板不引用 Key：无需 Key 即可解析
        val keylessCfg = CustomSearchConfig(auth = CustomAuth.NONE, method = CustomMethod.GET, bodyTemplate = "")
        val keyless = bearer.copy(apiKey = null, endpoint = "https://api.example.com/s?q={{query}}&n={{count}}", custom = keylessCfg)
        val keylessAccess = resolveFrom(keyless, null) { null }
        assertEquals("", keylessAccess?.apiKey)
        assertEquals("https://api.example.com/s?q={{query}}&n={{count}}", keylessAccess?.searchUrl)
        assertEquals(keylessCfg, keylessAccess?.custom)
        // 模板引用 apiKey → 即使 NONE 也必须填
        assertNull(resolveFrom(keyless.copy(endpoint = "https://api.example.com/s?q={{query}}&k={{apiKey}}"), null) { null })
        // 配置错误（路径坏 / body 非法 / 地址无效）一律不可用
        assertNull(resolveFrom(bearer.copy(apiKey = "ck", custom = CustomSearchConfig(resultsPath = "")), null) { null })
        assertNull(resolveFrom(bearer.copy(apiKey = "ck", custom = CustomSearchConfig(bodyTemplate = "{")), null) { null })
        assertNull(resolveFrom(bearer.copy(apiKey = "ck", endpoint = "not-a-url"), null) { null })
        assertNull(resolveFrom(bearer.copy(apiKey = "ck", endpoint = null), null) { null })
    }
}
