package com.dhhxfggg.pjm.domain.ai.search

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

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

/**
 * SEARXNG 实例地址归一化：去首尾空白与尾部斜杠；可能带路径前缀，原样保留。
 */
internal fun normalizeSearxngEndpoint(endpoint: String): String = endpoint.trim().trimEnd('/')

/**
 * 把对话服务的 baseUrl 拼成 DeepSeek 的搜索接口地址。
 *
 * 对话档案里的地址已经包含 `/v1`（否则聊天请求本身就不对），
 * 所以这里只做尾部斜杠归一化，**不擅自补 /v1**：补错了会把请求打到
 * 一个不存在的路径，而错误信息完全指不到这一层。
 */
internal fun deepSeekEndpoint(
    baseUrl: String,
    path: String,
): String {
    val root =
        baseUrl
            .trim()
            .trimEnd('/')
            // 用户可能把「完整的 chat/completions 地址」填进了服务地址；
            // 搜索接口要的是它的上一级
            .removeSuffix("/chat/completions")
    return root + "/" + path.trimStart('/')
}

/**
 * 「联网搜索到底能不能用、用哪个 Key」的唯一判定（纯逻辑，不碰 Keystore）。
 *
 * @param settings 当前搜索配置
 * @param activeProfile 当前对话档案（只有 DeepSeek 无专用 Key 时才需要）
 * @param loadProfileKey 读取某份对话档案的 Key（生产实现走 Keystore，测试传内存值）
 * @return 可用的访问凭据；不满足条件返回 null
 */
internal fun resolveFrom(
    settings: SearchSettings,
    activeProfile: AiProviderProfile?,
    loadProfileKey: (String) -> String?,
): SearchAccess? {
    if (!settings.enabled) return null
    val provider = settings.provider ?: return null
    if (settings.missing != null) return null
    val dedicated = settings.apiKey?.takeIf { it.isNotBlank() }
    return when (provider) {
        SearchProvider.DEEPSEEK -> {
            if (dedicated != null) {
                // 单独填过就用单独那一份（官方地址）
                SearchAccess(SearchProvider.DEEPSEEK, dedicated)
            } else {
                // 复用当前对话服务：同一个平台本来就不该要求两个 Key。
                // 只复用官方 DeepSeek 端点：自定义中转网关不保证实现 /tools/search，
                // 把它的 Key 发到 gw.example/v1/tools/search 既可能 404，也扩大了凭据的暴露面。
                val profile = activeProfile ?: return null
                val base = profile.baseUrl.trim().trimEnd('/')
                if (!isOfficialDeepSeekHost(base)) return null
                val key = loadProfileKey(profile.id)?.takeIf { it.isNotBlank() } ?: return null
                SearchAccess(SearchProvider.DEEPSEEK, key, base)
            }
        }
        SearchProvider.SEARXNG ->
            SearchAccess(
                SearchProvider.SEARXNG,
                dedicated.orEmpty(),
                endpoint = normalizeSearxngEndpoint(settings.endpoint.orEmpty()),
            )
        SearchProvider.CUSTOM ->
            SearchAccess(
                SearchProvider.CUSTOM,
                dedicated.orEmpty(),
                endpoint = settings.endpoint.orEmpty().trim(),
                custom = settings.custom,
            )
        else -> SearchAccess(provider, dedicated.orEmpty())
    }
}

/**
 * 是否官方 DeepSeek 端点。必须按解析后的主机名精确判断：
 * 字符串 startsWith 会把 `api.deepseek.com.evil.example` 也当成官方。
 */
internal fun isOfficialDeepSeekHost(baseUrl: String): Boolean {
    val base = baseUrl.trim().trimEnd('/')
    val host = base.toHttpUrlOrNull()?.host?.lowercase() ?: return false
    return host == "api.deepseek.com" || host.endsWith(".api.deepseek.com")
}

/**
 * 联网搜索凭据解析器：唯一回答「现在能不能搜、用哪份 Key 与地址」。
 *
 * 搜索服务的 Key 有两种来源：
 * 1. **DeepSeek 官方搜索**可以复用当前官方对话服务的 Key（专用 Key 优先）；
 * 2. 其余服务用自己的 Key；SearXNG 的访问令牌与 CUSTOM 的 Key 都可以为空（取决于鉴权方式）。
 * 工具是否出现在清单里、工具执行、网页正文提取都问它，不各自判定。
 */
@Singleton
class SearchAccessResolver
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val settingsStore: SearchSettingsStore,
        private val providerStore: AiProviderStore,
    ) {
        suspend fun resolve(): SearchAccess? {
            val settings = settingsStore.load()
            val provider = settings.provider
            // 只有 DeepSeek 没填专用 Key 时才需要看当前对话档案。
            val active = if (provider == SearchProvider.DEEPSEEK && settings.apiKey.isNullOrBlank()) providerStore.loadActive() else null
            return resolveFrom(settings, active) { id -> AiCredentialStore.loadForProfile(context, id) }
        }
    }
