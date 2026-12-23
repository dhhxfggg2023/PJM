package com.dhhxfggg.pjm.domain.ai.search

/**
 * 可用的联网搜索服务（稳定 id 见 [id]，落库用，不要改）。
 *
 * 能力分两类：
 *  - **搜索 + 正文提取**（[supportsExtract] = true）：DeepSeek、Tavily、Firecrawl、Exa，
 *    模型读网页时由服务方抓取正文；
 *  - **仅搜索**（[supportsExtract] = false）：Brave、博查、Serper、SearXNG 与自定义接口，
 *    搜索结果由服务方返回，网页正文由应用直连抓取（仍受联网搜索开关与 SEARCH 授权约束）。
 *
 * @property id 稳定标识（落库用，不要改）
 * @property title 品牌显示名（给模型载荷、日志用，不直接上界面；界面按 id 本地化）
 * @property keyUrl 去哪申请 Key；空串表示没有申请页（自建/自定义服务）
 * @property supportsExtract 是否支持服务方提取网页正文
 * @property requiresEndpoint 是否需要用户填写服务地址/请求地址模板
 * @property keyOptional 是否不填 Key 也能工作（SearXNG 公共实例、DeepSeek 复用对话 Key）
 * @property sharesChatKey 是否可复用当前对话服务的 Key（仅 DeepSeek）
 * @property requiresOwnKey 是否必须单独填写该平台的专用 Key（仅搜索的固定平台与独立 Key 服务）
 */
enum class SearchProvider(
    val id: String,
    val title: String,
    val keyUrl: String,
    val supportsExtract: Boolean,
    val requiresEndpoint: Boolean,
    val keyOptional: Boolean,
    val sharesChatKey: Boolean,
    val requiresOwnKey: Boolean,
) {
    DEEPSEEK(
        id = "deepseek",
        title = "DeepSeek 官方搜索",
        keyUrl = "https://platform.deepseek.com/api_keys",
        supportsExtract = true,
        requiresEndpoint = false,
        // 专用 Key 可填可不填：不填时由 Resolver 复用当前官方对话服务的 Key。
        keyOptional = true,
        sharesChatKey = true,
        requiresOwnKey = false,
    ),

    TAVILY(
        id = "tavily",
        title = "Tavily",
        keyUrl = "https://app.tavily.com/home",
        supportsExtract = true,
        requiresEndpoint = false,
        keyOptional = false,
        sharesChatKey = false,
        requiresOwnKey = true,
    ),

    BRAVE(
        id = "brave",
        title = "Brave Search",
        keyUrl = "https://api-dashboard.search.brave.com/",
        supportsExtract = false,
        requiresEndpoint = false,
        keyOptional = false,
        sharesChatKey = false,
        requiresOwnKey = true,
    ),

    BOCHA(
        id = "bocha",
        title = "博查 AI 搜索",
        keyUrl = "https://open.bochaai.com/",
        supportsExtract = false,
        requiresEndpoint = false,
        keyOptional = false,
        sharesChatKey = false,
        requiresOwnKey = true,
    ),

    FIRECRAWL(
        id = "firecrawl",
        title = "Firecrawl",
        keyUrl = "https://www.firecrawl.dev/app/api-keys",
        supportsExtract = true,
        requiresEndpoint = false,
        keyOptional = false,
        sharesChatKey = false,
        requiresOwnKey = true,
    ),

    EXA(
        id = "exa",
        title = "Exa",
        keyUrl = "https://dashboard.exa.ai/api-keys",
        supportsExtract = true,
        requiresEndpoint = false,
        keyOptional = false,
        sharesChatKey = false,
        requiresOwnKey = true,
    ),

    SERPER(
        id = "serper",
        title = "Serper",
        keyUrl = "https://serper.dev/",
        supportsExtract = false,
        requiresEndpoint = false,
        keyOptional = false,
        sharesChatKey = false,
        requiresOwnKey = true,
    ),

    SEARXNG(
        id = "searxng",
        title = "SearXNG",
        // 自建或公共服务，没有统一的申请页。
        keyUrl = "",
        supportsExtract = false,
        requiresEndpoint = true,
        // 可选访问令牌：公开实例通常无需鉴权。
        keyOptional = true,
        sharesChatKey = false,
        requiresOwnKey = false,
    ),

    CUSTOM(
        id = "custom",
        title = "Custom search",
        keyUrl = "",
        supportsExtract = false,
        requiresEndpoint = true,
        // 是否必须 Key 取决于自定义的鉴权方式与模板占位符，由 CustomSearchConfig 动态判断。
        keyOptional = false,
        sharesChatKey = false,
        requiresOwnKey = false,
    ),
    ;

    companion object {
        /** 按 id 找；认不出时返回 null（老数据里可能有已下线服务） */
        fun byId(id: String?): SearchProvider? = entries.firstOrNull { it.id == id }
    }
}
