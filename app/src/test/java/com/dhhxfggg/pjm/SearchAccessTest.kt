package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.SearchAccess
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.deepSeekEndpoint
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 搜索接口地址的拼装规则。
 *
 * DeepSeek 搜索复用当前对话服务的 baseUrl 与 Key，所以地址来自用户填的
 * provider 地址（通常带 /v1，也有人误填到 /chat/completions）。
 * 拼错一级就是 404，而错误信息完全指不到这一层。
 */
class SearchAccessTest {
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
}
