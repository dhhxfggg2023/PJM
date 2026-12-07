package com.dhhxfggg.pjm.ui.screen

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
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

        // ---- 授权范围 ----
        SettingsCategory(title = stringResource(R.string.ai_group_permission)) {
            Text(
                text = stringResource(R.string.ai_desc_permission_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            // 六个开关，一个动作类别一个。
            // 「关」= 这条路不存在（模型收到拒绝理由）；「开」= 走得到，但执行前弹卡问人。
            // 唯一例外是清单读取：它是只读且无副作用，开着就静默返回。
            SettingsSwitch(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_allow_read_meta),
                description = stringResource(R.string.ai_desc_allow_read_meta),
                checked = state.policy.allowReadMeta,
                onCheckedChange = viewModel::setAllowReadMeta,
            )
            SettingsSwitch(
                icon = iconPack.setLog,
                title = stringResource(R.string.ai_allow_read_content),
                description = stringResource(R.string.ai_desc_allow_read_content),
                checked = state.policy.allowReadContent,
                onCheckedChange = viewModel::setAllowReadContent,
            )
            SettingsSwitch(
                icon = iconPack.setTheme,
                title = stringResource(R.string.ai_allow_settings),
                description = stringResource(R.string.ai_desc_allow_settings),
                checked = state.policy.allowSettings,
                onCheckedChange = viewModel::setAllowSettings,
            )
            SettingsSwitch(
                icon = iconPack.actionRename,
                title = stringResource(R.string.ai_allow_write_content),
                description = stringResource(R.string.ai_desc_allow_write_content),
                checked = state.policy.allowWriteContent,
                onCheckedChange = viewModel::setAllowWriteContent,
            )
            SettingsSwitch(
                icon = iconPack.actionDelete,
                title = stringResource(R.string.ai_allow_delete),
                description = stringResource(R.string.ai_desc_allow_delete),
                checked = state.policy.allowDelete,
                onCheckedChange = viewModel::setAllowDelete,
            )
            SettingsSwitch(
                icon = iconPack.setBackup,
                title = stringResource(R.string.ai_allow_system),
                description = stringResource(R.string.ai_desc_allow_system),
                checked = state.policy.allowSystem,
                onCheckedChange = viewModel::setAllowSystem,
            )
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
