package com.dhhxfggg.pjm.ui.screen

import androidx.annotation.StringRes
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.search.CustomAuth
import com.dhhxfggg.pjm.domain.ai.search.CustomIssue
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchConfig
import com.dhhxfggg.pjm.domain.ai.search.SearchMissing
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings

/**
 * 搜索服务在界面上的本地化文案映射（品牌 `title` 只给模型载荷与日志用，绝不直接上界面）。
 * 放在 UI 层：domain 不认识 R，也不该认识。
 */
@StringRes
internal fun providerNameRes(provider: SearchProvider): Int =
    when (provider) {
        SearchProvider.DEEPSEEK -> R.string.ai_search_provider_deepseek
        SearchProvider.TAVILY -> R.string.ai_search_provider_tavily
        SearchProvider.BRAVE -> R.string.ai_search_provider_brave
        SearchProvider.BOCHA -> R.string.ai_search_provider_bocha
        SearchProvider.FIRECRAWL -> R.string.ai_search_provider_firecrawl
        SearchProvider.EXA -> R.string.ai_search_provider_exa
        SearchProvider.SERPER -> R.string.ai_search_provider_serper
        SearchProvider.SEARXNG -> R.string.ai_search_provider_searxng
        SearchProvider.CUSTOM -> R.string.ai_search_provider_custom
    }

@StringRes
internal fun providerDescRes(provider: SearchProvider): Int =
    when (provider) {
        SearchProvider.DEEPSEEK -> R.string.ai_search_provider_desc_deepseek
        SearchProvider.TAVILY -> R.string.ai_search_provider_desc_tavily
        SearchProvider.BRAVE -> R.string.ai_search_provider_desc_brave
        SearchProvider.BOCHA -> R.string.ai_search_provider_desc_bocha
        SearchProvider.FIRECRAWL -> R.string.ai_search_provider_desc_firecrawl
        SearchProvider.EXA -> R.string.ai_search_provider_desc_exa
        SearchProvider.SERPER -> R.string.ai_search_provider_desc_serper
        SearchProvider.SEARXNG -> R.string.ai_search_provider_desc_searxng
        SearchProvider.CUSTOM -> R.string.ai_search_provider_desc_custom
    }

/** 能力一句话：服务方提取正文，还是应用直连取正文 */
@StringRes
internal fun capabilityRes(provider: SearchProvider): Int = if (provider.supportsExtract) R.string.ai_search_capability_extract else R.string.ai_search_capability_search_only

@StringRes
internal fun customAuthLabelRes(auth: CustomAuth): Int =
    when (auth) {
        CustomAuth.NONE -> R.string.ai_search_custom_auth_none
        CustomAuth.BEARER -> R.string.ai_search_custom_auth_bearer
        CustomAuth.X_API_KEY -> R.string.ai_search_custom_auth_x_api_key
        CustomAuth.X_SUBSCRIPTION_TOKEN -> R.string.ai_search_custom_auth_x_subscription_token
    }

@StringRes
internal fun customIssueMessageRes(issue: CustomIssue): Int =
    when (issue) {
        CustomIssue.URL_TEMPLATE_MISSING -> R.string.ai_search_custom_url_required
        CustomIssue.URL_TEMPLATE_INVALID -> R.string.ai_search_custom_invalid_url
        CustomIssue.BODY_TEMPLATE_INVALID_JSON -> R.string.ai_search_custom_invalid_body
        CustomIssue.RESULTS_PATH_INVALID -> R.string.ai_search_custom_invalid_results_path
        CustomIssue.TITLE_PATH_INVALID -> R.string.ai_search_custom_invalid_title_path
        CustomIssue.URL_PATH_INVALID -> R.string.ai_search_custom_invalid_url_path
        CustomIssue.SNIPPET_PATH_INVALID -> R.string.ai_search_custom_invalid_snippet_path
    }

/**
 * 开关下方那句状态：没选服务 / 缺 Key / 缺地址 / 地址无效 / 自定义配置不全 / 将复用对话 Key / 可用。
 * 只有 DeepSeek 未填专用 Key 时才说「复用对话 Key」；SearXNG 与自定义永远不会显示这句。
 */
@StringRes
internal fun searchStatusRes(settings: SearchSettings): Int {
    if (settings.provider == null) return R.string.ai_search_need_provider
    return when (settings.missing) {
        SearchMissing.NO_PROVIDER -> R.string.ai_search_need_provider
        SearchMissing.MISSING_KEY -> R.string.ai_search_need_key
        SearchMissing.MISSING_ENDPOINT -> R.string.ai_search_need_endpoint
        SearchMissing.INVALID_ENDPOINT -> R.string.ai_search_invalid_endpoint
        SearchMissing.INVALID_CUSTOM -> R.string.ai_search_custom_incomplete
        null ->
            when {
                !settings.enabled -> R.string.ai_search_ready_off
                settings.reusesChatKey -> R.string.ai_search_will_reuse_chat_key
                else -> R.string.ai_search_ready
            }
    }
}

/** 主页面 Key 入口的标题：DeepSeek 专用（可选）/ SearXNG 访问令牌（可选）/ 其余搜索服务 Key */
@StringRes
internal fun searchKeyTitleRes(provider: SearchProvider): Int =
    when (provider) {
        SearchProvider.DEEPSEEK -> R.string.ai_search_key_title_deepseek
        SearchProvider.SEARXNG -> R.string.ai_search_key_title_searxng
        else -> R.string.ai_search_key_title
    }

/** Key 弹窗的说明：区分对话复用 Key、SearXNG 访问令牌与平台专用 Key */
@StringRes
internal fun searchKeyDescRes(provider: SearchProvider): Int =
    when (provider) {
        SearchProvider.DEEPSEEK -> R.string.ai_search_key_desc_deepseek
        SearchProvider.SEARXNG -> R.string.ai_search_key_desc_searxng
        else -> R.string.ai_search_key_desc_platform
    }

/** 自定义搜索当前配置是否需要 Key（鉴权方式非 NONE 或模板引用了 {{apiKey}}） */
internal fun customNeedsKey(
    settings: SearchSettings,
    custom: CustomSearchConfig = settings.custom,
): Boolean = custom.requiresKey(settings.endpoint)
