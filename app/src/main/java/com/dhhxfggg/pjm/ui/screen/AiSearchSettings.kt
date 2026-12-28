package com.dhhxfggg.pjm.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.tool.SearchTestOutcome
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

internal fun isSearchTestSuccess(outcome: SearchTestOutcome): Boolean = outcome is SearchTestOutcome.Success

@StringRes
internal fun searchTestOutcomeResId(outcome: SearchTestOutcome): Int =
    when (outcome) {
        is SearchTestOutcome.Success -> R.string.ai_search_test_ok
        SearchTestOutcome.NotConfigured -> R.string.ai_search_test_not_configured
        SearchTestOutcome.Unavailable -> R.string.ai_search_test_unavailable
        is SearchTestOutcome.Failure -> R.string.ai_search_test_failed
    }

/**
 * 联网搜索页：用哪家搜索、Key / 地址 / 自定义协议填什么。
 *
 * 与「授权与工具」分开：授权范围管的是「准不准 AI 上网」，
 * 这一页管的是「上网时用哪家、凭据是什么」——一个是闸门，一个是配置。
 * 混在一起时用户会以为「填了 Key 就等于授权了」。
 *
 * 文案全部按 provider id 本地化（见 [AiSearchLabels]）；中文品牌名只进模型载荷与日志。
 */
@Composable
internal fun AiSearchSettings(
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    val settings = state.searchSettings
    var showSearchPicker by remember { mutableStateOf(false) }
    var showSearchKey by remember { mutableStateOf(false) }
    var showEndpoint by remember { mutableStateOf(false) }
    var showCustom by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.ai_search_group)) {
            Text(
                text = stringResource(R.string.ai_search_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            SettingsSwitch(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_search_enable),
                description = stringResource(searchStatusRes(settings)),
                checked = settings.enabled,
                onCheckedChange = { viewModel.saveSearch(settings.copy(enabled = it)) },
            )
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter)) {
                TextActionButton(
                    text = stringResource(R.string.ai_search_test_connection),
                    icon = iconPack.actionCheck,
                    enabled = !state.searchTesting,
                    onClick = { viewModel.testSearchConnection() },
                )
            }
            state.searchTestResult?.let { result ->
                val formatArgs: Array<out Any> =
                    when (result) {
                        is SearchTestOutcome.Success -> arrayOf<Any>(result.providerTitle, result.hitCount)
                        is SearchTestOutcome.Failure -> arrayOf<Any>(result.reason)
                        SearchTestOutcome.NotConfigured, SearchTestOutcome.Unavailable -> emptyArray<Any>()
                    }
                Text(
                    text = stringResource(searchTestOutcomeResId(result), *formatArgs),
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (isSearchTestSuccess(result)) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
                )
            }
            SettingsButton(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_search_provider),
                description =
                    settings.provider?.let { stringResource(providerNameRes(it)) }
                        ?: stringResource(R.string.ai_search_not_configured),
                onClick = { showSearchPicker = true },
            )
            settings.provider?.let { provider ->
                Text(
                    text = stringResource(capabilityRes(provider)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
                )
                if (provider.requiresEndpoint) {
                    SettingsButton(
                        icon = iconPack.actionOpen,
                        title = stringResource(endpointTitleRes(provider)),
                        description =
                            settings.endpoint?.trim()?.takeIf { it.isNotEmpty() }
                                ?: stringResource(R.string.ai_search_endpoint_unset),
                        onClick = { showEndpoint = true },
                    )
                }
                if (shouldShowKeyEntry(provider, settings)) {
                    SettingsButton(
                        icon = iconPack.actionOpen,
                        title = stringResource(searchKeyTitleRes(provider)),
                        description = keyEntrySummary(provider, settings),
                        onClick = { showSearchKey = true },
                    )
                }
                if (provider == SearchProvider.CUSTOM) {
                    Text(
                        text = customSummaryLine(settings.custom),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
                    )
                    SettingsButton(
                        icon = iconPack.settings,
                        title = stringResource(R.string.ai_search_custom_title),
                        description = stringResource(R.string.ai_search_custom_method) + " " + settings.custom.method.name + " · " + stringResource(customAuthLabelRes(settings.custom.auth)),
                        onClick = { showCustom = true },
                    )
                }
                if (provider == SearchProvider.DEEPSEEK) {
                    DeepSeekReuseHint()
                }
            }
        }
        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }

    if (showSearchPicker) {
        val current = settings.provider
        PjmAeroDialog(
            onDismissRequest = { showSearchPicker = false },
            title = stringResource(R.string.ai_search_pick_provider),
            confirmButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showSearchPicker = false },
                )
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Hair),
            ) {
                SearchProvider.entries.forEach { provider ->
                    SettingsButton(
                        icon = iconPack.actionSearch,
                        title = stringResource(providerNameRes(provider)),
                        description = stringResource(providerDescRes(provider)),
                        accent = if (provider == current) MaterialTheme.colorScheme.primary else null,
                        onClick = {
                            showSearchPicker = false
                            if (provider != current) {
                                // 换服务时用统一 helper 清掉旧 Key 与地址、重置自定义协议：
                                // 不同平台的 Key / 地址不通用，留着只会让新服务一直 401 或打错地址。
                                viewModel.saveSearch(settings.selectProvider(provider))
                            }
                        },
                    )
                }
            }
        }
    }

    if (showSearchKey) {
        val provider = settings.provider ?: return
        SearchKeyDialog(
            provider = provider,
            settings = settings,
            hasKey = !settings.apiKey.isNullOrBlank(),
            onSave = { key ->
                showSearchKey = false
                viewModel.saveSearch(settings.copy(apiKey = key))
            },
            onClear = {
                showSearchKey = false
                viewModel.saveSearch(settings.copy(apiKey = null))
            },
            onDismiss = { showSearchKey = false },
        )
    }

    if (showEndpoint) {
        val provider = settings.provider ?: return
        if (provider.requiresEndpoint) {
            SearchEndpointDialog(
                provider = provider,
                current = settings.endpoint,
                onSave = { endpoint ->
                    showEndpoint = false
                    viewModel.saveSearch(settings.copy(endpoint = endpoint))
                },
                onClear = {
                    showEndpoint = false
                    viewModel.saveSearch(settings.copy(endpoint = null))
                },
                onDismiss = { showEndpoint = false },
            )
        }
    }

    if (showCustom && settings.provider == SearchProvider.CUSTOM) {
        CustomSearchDialog(
            settings = settings,
            onFillKey = {
                showCustom = false
                showSearchKey = true
            },
            onSave = { next ->
                showCustom = false
                viewModel.saveSearch(next)
            },
            onDismiss = { showCustom = false },
        )
    }
}
