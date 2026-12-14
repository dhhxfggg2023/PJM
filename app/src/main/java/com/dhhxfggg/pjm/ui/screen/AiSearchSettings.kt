package com.dhhxfggg.pjm.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

/**
 * 联网搜索页：用哪家搜索、Key 填什么。
 *
 * 与「授权与工具」分开：授权范围管的是「准不准 AI 上网」，
 * 这一页管的是「上网时用哪家、凭据是什么」——一个是闸门，一个是配置。
 * 混在一起时用户会以为「填了 Key 就等于授权了」。
 */
@Composable
internal fun AiSearchSettings(
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showSearchPicker by remember { mutableStateOf(false) }
    var showSearchKey by remember { mutableStateOf(false) }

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
                description =
                    when {
                        state.searchSettings.provider == null -> stringResource(R.string.ai_search_need_provider)
                        state.searchSettings.provider?.needsKey == false -> stringResource(R.string.ai_search_use_chat_key)
                        state.searchSettings.isUsable -> stringResource(R.string.ai_search_ready)
                        else -> stringResource(R.string.ai_search_need_key)
                    },
                checked = state.searchSettings.enabled,
                onCheckedChange = { viewModel.saveSearch(state.searchSettings.copy(enabled = it)) },
            )
            SettingsButton(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_search_provider),
                description =
                    state.searchSettings.provider?.title
                        ?: stringResource(R.string.ai_search_not_configured),
                onClick = { showSearchPicker = true },
            )
            state.searchSettings.provider?.let { provider ->
                if (provider.needsKey) {
                    SettingsButton(
                        icon = iconPack.actionOpen,
                        title = stringResource(R.string.ai_search_key_title),
                        description =
                            if (state.searchSettings.apiKey.isNullOrBlank()) {
                                stringResource(R.string.ai_search_key_unset)
                            } else {
                                stringResource(R.string.ai_search_key_set)
                            },
                        onClick = { showSearchKey = true },
                    )
                } else {
                    Text(
                        text = stringResource(R.string.ai_search_deepseek_reuse),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
                    )
                }
            }
        }
        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }

    if (showSearchPicker) {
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
            Column {
                SearchProvider.entries.forEach { provider ->
                    SettingsButton(
                        icon = iconPack.actionSearch,
                        title = provider.title,
                        description = null,
                        onClick = {
                            showSearchPicker = false
                            // 换服务时把旧 Key 一起清掉：两家平台的 Key 不通用，
                            // 留着只会让新服务一直 401，而用户以为自己填过了。
                            viewModel.saveSearch(
                                state.searchSettings.copy(providerId = provider.id, apiKey = null),
                            )
                        },
                    )
                }
            }
        }
    }

    if (showSearchKey) {
        val provider = state.searchSettings.provider
        SearchKeyDialog(
            provider = provider,
            hasKey = !state.searchSettings.apiKey.isNullOrBlank(),
            onSave = { key ->
                showSearchKey = false
                viewModel.saveSearch(state.searchSettings.copy(apiKey = key))
            },
            onClear = {
                showSearchKey = false
                viewModel.saveSearch(state.searchSettings.copy(apiKey = null))
            },
            onDismiss = { showSearchKey = false },
        )
    }
}

/**
 * 搜索服务 Key 的输入弹窗。
 *
 * ### 为什么不复用模型 Key 的那个弹窗
 * 两者字段一样，但**说明文字必须不同**：模型 Key 那个讲的是「这份档案的凭据」，
 * 而这里最容易犯的错是把**对话模型的 Key** 填进来 —— 两个平台、两个账号，
 * 填错了只会一直无权限，而错误信息完全指不到这一层。
 */
@Composable
private fun SearchKeyDialog(
    provider: SearchProvider?,
    hasKey: Boolean,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var key by remember { mutableStateOf("") }
    val context = LocalContext.current
    val cannotOpenMsg = stringResource(R.string.ai_providers_cannot_open_browser)

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_search_key_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_action_save_api_key),
                enabled = key.isNotBlank(),
                onClick = { onSave(key.trim()) },
            )
        },
        dismissButton = {
            if (hasKey) {
                TextActionButton(
                    text = stringResource(R.string.ai_action_clear_api_key),
                    onClick = onClear,
                )
            } else {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = onDismiss,
                )
            }
        },
    ) {
        Column {
            Text(
                text = stringResource(R.string.ai_search_key_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
            )
            PjmTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_search_key_title),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            // 「去哪拿 Key」：用户最卡的一步就是找这个页面
            provider?.let { p ->
                Spacer(Modifier.height(PjmSpacing.Small))
                TextActionButton(
                    text = stringResource(R.string.ai_search_get_key),
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.keyUrl)))
                        }.onFailure {
                            AppNoticeBus.warning(title = cannotOpenMsg)
                        }
                    },
                )
            }
        }
    }
}
