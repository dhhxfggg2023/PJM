package com.dhhxfggg.pjm.domain.ai.search

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一次搜索请求实际要用的凭据。
 *
 * @property provider 用哪家
 * @property apiKey 发请求的 Key
 * @property deepSeekBaseUrl DeepSeek 兼容网关的接口前缀（来自当前对话档案的 baseUrl）；
 *   null 表示用官方地址。Tavily 不使用这个字段。
 */
data class SearchAccess(
    val provider: SearchProvider,
    val apiKey: String,
    val deepSeekBaseUrl: String? = null,
) {
    /** 搜索接口地址 */
    val searchUrl: String
        get() =
            when (provider) {
                SearchProvider.TAVILY -> TAVILY_SEARCH_URL
                SearchProvider.DEEPSEEK -> deepSeekEndpoint(deepSeekBaseUrl ?: DEEPSEEK_OFFICIAL_BASE, "tools/search")
            }

    /** 按 URL 取正文的接口地址 */
    val fetchUrl: String
        get() =
            when (provider) {
                SearchProvider.TAVILY -> TAVILY_EXTRACT_URL
                SearchProvider.DEEPSEEK -> deepSeekEndpoint(deepSeekBaseUrl ?: DEEPSEEK_OFFICIAL_BASE, "tools/fetch")
            }

    companion object {
        const val DEEPSEEK_OFFICIAL_BASE = "https://api.deepseek.com/v1"
        const val TAVILY_SEARCH_URL = "https://api.tavily.com/search"
        const val TAVILY_EXTRACT_URL = "https://api.tavily.com/extract"
    }
}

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
 * 「联网搜索到底能不能用、用哪个 Key」的唯一判定。
 *
 * ### 为什么需要它
 * 搜索服务的 Key 有两种来源：
 * 1. **DeepSeek 官方搜索**复用当前对话服务的 Key（同一平台、同一个 Key），
 *    用户不需要再申请一份；对话服务是兼容网关时，地址与 Key 也一起复用 ——
 *    只要那个网关实现了 `/tools/search`。
 * 2. Tavily 是另一个平台，必须单独填写。
 *
 * 以前两处各自读 `SearchSettings.apiKey`：填了才有工具、没填就永远没有搜索，
 * 而 DeepSeek 用户明明已经填过同一个 Key。现在把「解析出真正的凭据」收在这里，
 * 工具执行与「工具要不要出现在清单里」都问它。
 */
@Singleton
class SearchAccessResolver
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val settingsStore: SearchSettingsStore,
        private val providerStore: AiProviderStore,
    ) {
        /**
         * 解析当前可用的搜索凭据；不能用时返回 null。
         *
         * 判定顺序：
         * 1. 开关没开 / 没选服务 → null；
         * 2. Tavily：必须有它自己的 Key；
         * 3. DeepSeek：优先用用户单独填的搜索 Key（老配置）；
         *    没有就复用当前对话档案的 Key 与 baseUrl。
         */
        suspend fun resolve(): SearchAccess? {
            val settings = settingsStore.load()
            if (!settings.enabled) return null
            val provider = settings.provider ?: return null
            val dedicated = settings.apiKey?.takeIf { it.isNotBlank() }

            if (provider == SearchProvider.TAVILY) {
                return dedicated?.let { SearchAccess(SearchProvider.TAVILY, it) }
            }

            // DeepSeek：单独填过就用单独那一份（官方地址）
            if (dedicated != null) {
                return SearchAccess(SearchProvider.DEEPSEEK, dedicated)
            }
            // 否则复用当前对话服务：同一个平台本来就不该要求两个 Key。
            // 只复用官方 DeepSeek 端点：自定义中转网关不保证实现 /tools/search，
            // 把它的 Key 发到 gw.example/v1/tools/search 既可能 404，也扩大了凭据的暴露面。
            val profile = providerStore.loadActive() ?: return null
            val base = profile.baseUrl.trim().trimEnd('/')
            // 必须按解析后的主机名精确判断：字符串 startsWith 会把 api.deepseek.com.evil.example 也当成官方。
            val host = base.toHttpUrlOrNull()?.host?.lowercase()
            val officialDeepSeek = host == "api.deepseek.com" || host?.endsWith(".api.deepseek.com") == true
            if (!officialDeepSeek) return null
            val key =
                AiCredentialStore
                    .loadForProfile(context, profile.id)
                    .takeIf { it.isNotBlank() } ?: return null
            return SearchAccess(SearchProvider.DEEPSEEK, key, base)
        }
    }
