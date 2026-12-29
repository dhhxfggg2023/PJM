package com.dhhxfggg.pjm.domain.ai.search

/**
 * 联网搜索配置还差什么 / 哪里不合法。界面与 Resolver 共用这一份判定。
 */
enum class SearchMissing {
    /** 还没选搜索服务 */
    NO_PROVIDER,

    /** 该服务必须填它自己的 Key，但还没填 */
    MISSING_KEY,

    /** SearXNG 实例地址或自定义请求地址模板为空 */
    MISSING_ENDPOINT,

    /** 地址不是有效的 http(s) URL（或模板代入后不是） */
    INVALID_ENDPOINT,

    /** 自定义搜索的请求体模板不是合法 JSON，或字段路径为空/格式不对 */
    INVALID_CUSTOM,
}

/**
 * 搜索配置快照。
 *
 * @property enabled 用户是否开了联网搜索
 * @property providerId 用哪家；null = 还没选
 * @property apiKey 该家的 Key（读取时已解密）；DeepSeek 可为空（复用对话 Key），SearXNG 可为空（无令牌访问）
 * @property endpoint SEARXNG 的实例地址；CUSTOM 的请求地址模板
 * @property custom CUSTOM 的请求/响应协议
 */
data class SearchSettings(
    val enabled: Boolean = false,
    val providerId: String? = null,
    val apiKey: String? = null,
    val endpoint: String? = null,
    val custom: CustomSearchConfig = CustomSearchConfig(),
) {
    /** 当前选中的服务 */
    val provider: SearchProvider? get() = SearchProvider.byId(providerId)

    /**
     * 配置缺什么（null = 配置本身完整）。**不看 [enabled]**：
     * 界面在开关关闭时也要如实说明「还差地址 / 还差 Key」。
     *
     * DeepSeek 的配置完整性由 Resolver 最终判定：专用 Key 为空时它还需要
     * 当前对话服务是官方 DeepSeek 且已填 Key，那是「是否可复用」而不是配置缺项。
     */
    val missing: SearchMissing?
        get() {
            val provider = provider ?: return SearchMissing.NO_PROVIDER
            val key = apiKey?.takeIf { it.isNotBlank() }
            val endpoint = endpoint?.trim().orEmpty()
            return when (provider) {
                SearchProvider.DEEPSEEK -> null
                SearchProvider.SEARXNG ->
                    when {
                        endpoint.isEmpty() -> SearchMissing.MISSING_ENDPOINT
                        !isValidHttpUrl(endpoint.trimEnd('/')) -> SearchMissing.INVALID_ENDPOINT
                        else -> null
                    }
                SearchProvider.CUSTOM -> {
                    if (endpoint.isEmpty()) return SearchMissing.MISSING_ENDPOINT
                    val issues = custom.issues(endpoint)
                    when {
                        CustomIssue.URL_TEMPLATE_INVALID in issues -> SearchMissing.INVALID_ENDPOINT
                        custom.requiresKey(endpoint) && key == null -> SearchMissing.MISSING_KEY
                        issues.isNotEmpty() -> SearchMissing.INVALID_CUSTOM
                        else -> null
                    }
                }
                else -> if (provider.requiresOwnKey && key == null) SearchMissing.MISSING_KEY else null
            }
        }

    /**
     * 能不能真的搜：开了、配置完整。
     * 单独一个 enabled 不能让工具出现在清单里 —— 必然失败的调用只会让模型反复重试。
     * 实际可用性仍以 [SearchAccessResolver] 解析出的凭据为准（DeepSeek 还可能缺可复用的对话 Key）。
     */
    val isUsable: Boolean get() = enabled && missing == null

    /** DeepSeek 没填专用 Key：界面说明它正在复用当前对话服务的 Key */
    val reusesChatKey: Boolean
        get() = provider == SearchProvider.DEEPSEEK && apiKey.isNullOrBlank()

    /**
     * 换服务：清掉旧 Key 与地址、把自定义协议恢复默认。
     * 不同平台的 Key 与地址不通用，留着只会让新服务一直 401 / 打错地址，而用户以为自己填过了。
     */
    fun selectProvider(next: SearchProvider): SearchSettings =
        copy(
            providerId = next.id,
            apiKey = null,
            endpoint = null,
            custom = CustomSearchConfig(),
        )
}
