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
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

/**
 * AI 助手设置页 —— **总线页**，不是编辑页。
 *
 * ### 三个入口，三个所有者
 *  - **模型服务** → [com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersScreen]（多份档案，各自有地址/模型/Key）
 *  - **人格**     → [AiPersonasScreen]（多份人格，各自有风格/硬规则）
 *  - 授权范围     → 本页直接管（只有两个开关，不值得单独一页）
 *
 * ### 为什么模型与人格都不在本页编辑
 * 两者都是**多条目**的：模型服务有 N 份档案，人格有 N 份。
 * 硬塞进本页会得到一个很长的表单 —— 地址、模型、Key 各要多份输入框，
 * 人格还要再来一份多行文本，加起来十几行，而用户根本分不清
 * 「哪一组是当前生效的」。独立成二级页面后，本页每一行只回答一个问题：
 * **现在生效的是什么**。
 *
 * ### 对话记录留在本页
 * 它是「清除全部」这一件不可逆操作，必须带二次确认，
 * 和授权范围一样属于「中枢」而不属于某个多条目集合。
 */
@Composable
internal fun AiSettings(
    onOpenProviders: () -> Unit = {},
    onOpenPersonas: () -> Unit = {},
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showClearHistory by remember { mutableStateOf(false) }
    var showSearchPicker by remember { mutableStateOf(false) }
    var showSearchKey by remember { mutableStateOf(false) }

    // 回调里要用到的文案在组合期先取好：
    // stringResource 只能在组合期调用，而保存结果是**回调**里才知道的。
    val historyClearedMsg = stringResource(R.string.ai_clear_history_done)
    val sessionCount = state.sessionCount
    val defaultPersona = state.defaultPersona

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        // ---- 模型服务 ----
        SettingsCategory(title = stringResource(R.string.ai_providers_title)) {
            SettingsButton(
                icon = iconPack.setAi,
                title = stringResource(R.string.ai_providers_manage),
                description = state.providerSummary ?: stringResource(R.string.ai_providers_manage_desc),
                onClick = onOpenProviders,
            )
        }

        // ---- 人格 ----
        SettingsCategory(title = stringResource(R.string.ai_personas_title)) {
            SettingsButton(
                icon = iconPack.persona,
                title = stringResource(R.string.ai_personas_manage),
                // 说明写「当前默认是哪份 + 总共几份」：
                // 只写「管理人格」的话，用户看不出自己现在用的是哪一份。
                description =
                    stringResource(
                        R.string.ai_personas_manage_desc,
                        defaultPersona.name.ifBlank { stringResource(R.string.ai_personas_untitled) },
                        state.personaBook.personas.size,
                    ),
                onClick = onOpenPersonas,
                accent = PresetLavender,
            )
        }

        // ---- 联网搜索 ----
        //
        // 单独成组而不是并进「授权范围」：授权范围那一组管的是「准不准」，
        // 而这里管的是「用哪家、Key 填什么」—— 一个是开关，一个是配置。
        // 混在一起用户会以为填了 Key 就等于授权了。
        SettingsCategory(title = stringResource(R.string.ai_search_group)) {
            Text(
                text = stringResource(R.string.ai_search_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            SettingsSwitch(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_search_enable),
                description =
                    when {
                        state.searchSettings.isUsable -> stringResource(R.string.ai_search_ready)
                        state.searchSettings.provider == null -> stringResource(R.string.ai_search_need_provider)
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
            // Key 那一行只在选了服务之后才有意义：没选服务时问「Key 填什么」无从说起。
            state.searchSettings.provider?.let { provider ->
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
            }
        }

        // ---- 授权范围 ----
        SettingsCategory(title = stringResource(R.string.ai_group_permission)) {
            Text(
                text = stringResource(R.string.ai_desc_permission_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            // 四个开关，按「最坏能造成什么」分组。
            // 「关」= 这条路不存在（模型收到拒绝理由）；
            // 「开」= 允许 AI 直接做这类操作，不会再弹确认卡。开关本身就是授权。
            SettingsSwitch(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_allow_read),
                description = stringResource(R.string.ai_desc_allow_read),
                checked = state.policy.allowRead,
                onCheckedChange = viewModel::setAllowRead,
            )
            SettingsSwitch(
                icon = iconPack.actionRename,
                title = stringResource(R.string.ai_allow_modify),
                description = stringResource(R.string.ai_desc_allow_modify),
                checked = state.policy.allowModify,
                onCheckedChange = viewModel::setAllowModify,
            )
            SettingsSwitch(
                icon = iconPack.actionDelete,
                title = stringResource(R.string.ai_allow_delete),
                description = stringResource(R.string.ai_desc_allow_delete),
                checked = state.policy.allowDelete,
                onCheckedChange = viewModel::setAllowDelete,
            )
            // 联网是第四个方向：前三个管「动不动我手机里的东西」，
            // 这一个管「能不能出门查东西」，所以单独一档。
            SettingsSwitch(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_allow_search),
                description = stringResource(R.string.ai_desc_allow_search),
                checked = state.policy.allowSearch,
                onCheckedChange = viewModel::setAllowSearch,
            )
            // ---- 执行前问一次 ----
            //
            // 上面四个开关是**上限**：关掉 = 这条路不存在。
            // 这一组决定「开着的时候要不要问一次」——
            // 两档模型下「允许」等于「AI 随时能做，不问」，
            // 而一个能删文件的 AI 不该由一个布尔开关就交出全部权限。
            Text(
                text = stringResource(R.string.ai_desc_ask_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            SettingsSwitch(
                icon = iconPack.stateWarning,
                title = stringResource(R.string.ai_ask_before_read),
                description = stringResource(R.string.ai_desc_ask_before_read),
                checked = state.policy.askBeforeRead,
                onCheckedChange = viewModel::setAskBeforeRead,
            )
            SettingsSwitch(
                icon = iconPack.stateWarning,
                title = stringResource(R.string.ai_ask_before_modify),
                description = stringResource(R.string.ai_desc_ask_before_modify),
                checked = state.policy.askBeforeModify,
                onCheckedChange = viewModel::setAskBeforeModify,
            )
            SettingsSwitch(
                icon = iconPack.stateWarning,
                title = stringResource(R.string.ai_ask_before_search),
                description = stringResource(R.string.ai_desc_ask_before_search),
                checked = state.policy.askBeforeSearch,
                onCheckedChange = viewModel::setAskBeforeSearch,
            )
            // 删除不提供「不再问」的选项：不可逆的操作永远逐次确认。
        }

        // ---- 对话记录 ----
        SettingsCategory(title = stringResource(R.string.ai_group_history)) {
            SettingsButton(
                icon = iconPack.actionDelete,
                title = stringResource(R.string.ai_action_clear_history),
                description =
                    if (sessionCount > 0) {
                        stringResource(R.string.ai_session_count, sessionCount) +
                            " · " +
                            stringResource(R.string.ai_desc_history)
                    } else {
                        stringResource(R.string.ai_no_session)
                    },
                onClick = { showClearHistory = true },
            )
        }

        Spacer(Modifier.height(24.dp))
        SettingsBottomSpacer()
    }

    // ---- 选搜索服务：两家都是「既能搜又能读正文」的，理由见 SearchProvider 的注释 ----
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

    // ---- 搜索服务 Key ----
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

    // ---- 清除对话记录：不可逆，先二次确认 ----
    if (showClearHistory) {
        PjmAeroDialog(
            onDismissRequest = { showClearHistory = false },
            title = stringResource(R.string.ai_clear_history_confirm_title),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.ai_clear_history_confirm),
                    onClick = {
                        showClearHistory = false
                        viewModel.clearHistory {
                            AppNoticeBus.info(title = historyClearedMsg)
                        }
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showClearHistory = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.ai_clear_history_confirm_desc, sessionCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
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
                modifier = Modifier.padding(bottom = 10.dp),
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
                Spacer(Modifier.height(8.dp))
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
