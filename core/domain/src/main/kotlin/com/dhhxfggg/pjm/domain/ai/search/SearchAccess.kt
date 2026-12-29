package com.dhhxfggg.pjm.domain.ai.search

/**
 * 一次搜索请求实际要用的凭据与地址。
 *
 * @property provider 用哪家
 * @property apiKey 发请求的 Key（没有时为**空串**；SearXNG 无令牌、CUSTOM 无鉴权时就是空串）
 * @property deepSeekBaseUrl DeepSeek 兼容网关的接口前缀（来自当前对话档案的 baseUrl）；
 *   null 表示用官方地址。其它服务不使用这个字段。
 * @property endpoint SEARXNG 归一化后的实例地址；CUSTOM 的请求 URL 模板（原样，调用时再代入）
 * @property custom CUSTOM 的请求/响应协议
 */
data class SearchAccess(
    val provider: SearchProvider,
    val apiKey: String,
    val deepSeekBaseUrl: String? = null,
    val endpoint: String? = null,
    val custom: CustomSearchConfig = CustomSearchConfig(),
) {
    /** 搜索接口地址；CUSTOM 返回原始 URL 模板（代入占位符后才得到最终地址） */
    val searchUrl: String
        get() =
            when (provider) {
                SearchProvider.DEEPSEEK -> deepSeekEndpoint(deepSeekBaseUrl ?: DEEPSEEK_OFFICIAL_BASE, "tools/search")
                SearchProvider.TAVILY -> TAVILY_SEARCH_URL
                SearchProvider.BRAVE -> BRAVE_SEARCH_URL
                SearchProvider.BOCHA -> BOCHA_SEARCH_URL
                SearchProvider.FIRECRAWL -> FIRECRAWL_SEARCH_URL
                SearchProvider.EXA -> EXA_SEARCH_URL
                SearchProvider.SERPER -> SERPER_SEARCH_URL
                SearchProvider.SEARXNG -> normalizeSearxngEndpoint(endpoint.orEmpty()) + "/search"
                SearchProvider.CUSTOM -> endpoint?.trim().orEmpty()
            }

    /** 按 URL 提取网页正文的接口地址；仅搜索服务返回 null */
    val fetchUrl: String?
        get() =
            when (provider) {
                SearchProvider.DEEPSEEK -> deepSeekEndpoint(deepSeekBaseUrl ?: DEEPSEEK_OFFICIAL_BASE, "tools/fetch")
                SearchProvider.TAVILY -> TAVILY_EXTRACT_URL
                SearchProvider.FIRECRAWL -> FIRECRAWL_SCRAPE_URL
                SearchProvider.EXA -> EXA_CONTENTS_URL
                SearchProvider.BRAVE,
                SearchProvider.BOCHA,
                SearchProvider.SERPER,
                SearchProvider.SEARXNG,
                SearchProvider.CUSTOM,
                -> null
            }

    companion object {
        const val DEEPSEEK_OFFICIAL_BASE = "https://api.deepseek.com/v1"
        const val TAVILY_SEARCH_URL = "https://api.tavily.com/search"
        const val TAVILY_EXTRACT_URL = "https://api.tavily.com/extract"
        const val FIRECRAWL_SEARCH_URL = "https://api.firecrawl.dev/v2/search"
        const val FIRECRAWL_SCRAPE_URL = "https://api.firecrawl.dev/v2/scrape"
        const val EXA_SEARCH_URL = "https://api.exa.ai/search"
        const val EXA_CONTENTS_URL = "https://api.exa.ai/contents"
        const val BRAVE_SEARCH_URL = "https://api.search.brave.com/res/v1/web/search"
        const val BOCHA_SEARCH_URL = "https://api.bocha.cn/v1/web-search"
        const val SERPER_SEARCH_URL = "https://google.serper.dev/search"
    }
}

/** SEARXNG 实例地址归一化：去首尾空白与尾部斜杠；可能带路径前缀，原样保留。 */
fun normalizeSearxngEndpoint(endpoint: String): String = endpoint.trim().trimEnd('/')

/** 把对话服务的 baseUrl 拼成 DeepSeek 的搜索接口地址；不擅自补 /v1。 */
fun deepSeekEndpoint(
    baseUrl: String,
    path: String,
): String {
    val root =
        baseUrl
            .trim()
            .trimEnd('/')
            .removeSuffix("/chat/completions")
    return root + "/" + path.trimStart('/')
}
