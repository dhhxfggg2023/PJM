package com.dhhxfggg.pjm.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchConfig
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 主页面要不要显示 Key 入口：
 *  - DeepSeek：专用搜索 Key 可选，入口始终显示（说明会写明留空将复用对话 Key）；
 *  - SearXNG：访问令牌可选，入口始终显示；
 *  - 其余专用平台：必须填写该平台自己的 Key；
 *  - CUSTOM：始终显示（用户可能先填 Key 再改鉴权/模板；当前不需要 Key 时摘要写明「当前配置无需 Key」）。
 */
internal fun shouldShowKeyEntry(
    provider: SearchProvider,
    settings: SearchSettings,
): Boolean =
    when (provider) {
        SearchProvider.DEEPSEEK,
        SearchProvider.SEARXNG,
        SearchProvider.CUSTOM,
        -> true
        else -> provider.requiresOwnKey
    }

/** Key 是否可选：DeepSeek 专用 Key、SearXNG 访问令牌、无需鉴权的 CUSTOM */
internal fun isKeyOptional(
    provider: SearchProvider,
    settings: SearchSettings,
): Boolean =
    when (provider) {
        SearchProvider.DEEPSEEK -> true
        SearchProvider.SEARXNG -> true
        SearchProvider.CUSTOM -> !settings.custom.requiresKey(settings.endpoint)
        else -> false
    }

/** 主页面 Key 入口的摘要文案 */
@Composable
internal fun keyEntrySummary(
    provider: SearchProvider,
    settings: SearchSettings,
): String {
    val hasKey = !settings.apiKey.isNullOrBlank()
    return when {
        hasKey && isKeyOptional(provider, settings) -> stringResource(R.string.ai_search_key_optional_set)
        hasKey -> stringResource(R.string.ai_search_key_set)
        provider == SearchProvider.DEEPSEEK -> stringResource(R.string.ai_search_key_optional_unset_deepseek)
        provider == SearchProvider.SEARXNG -> stringResource(R.string.ai_search_key_optional_unset_searxng)
        provider == SearchProvider.CUSTOM ->
            if (isKeyOptional(provider, settings)) {
                stringResource(R.string.ai_search_custom_key_optional_unset)
            } else {
                stringResource(R.string.ai_search_key_unset)
            }
        else -> stringResource(R.string.ai_search_key_unset)
    }
}

/** SearXNG 服务地址 / CUSTOM 请求地址模板入口的标题 */
@StringRes
internal fun endpointTitleRes(provider: SearchProvider): Int = if (provider == SearchProvider.CUSTOM) R.string.ai_search_endpoint_title_custom else R.string.ai_search_endpoint_title_searxng

/** 自定义搜索当前协议的一句话摘要：方法 · 鉴权 · 结果路径 */
@Composable
internal fun customSummaryLine(custom: CustomSearchConfig): String {
    val method = custom.method.name
    val auth = stringResource(customAuthLabelRes(custom.auth))
    return method + " · " + auth + " · " + custom.resultsPath.trim() + " → " + custom.titlePath.trim() + " / " + custom.urlPath.trim() + " / " + custom.snippetPath.trim()
}

/** DeepSeek 复用对话 Key 的说明（只对 DeepSeek 显示，且不写死「改用某家」） */
@Composable
internal fun DeepSeekReuseHint() {
    Text(
        text = stringResource(R.string.ai_search_deepseek_reuse),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
    )
}
