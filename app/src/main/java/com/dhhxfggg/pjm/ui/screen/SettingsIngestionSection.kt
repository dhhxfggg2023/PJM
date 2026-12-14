package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel

// 入库设置页：扫描范围、大小过滤与自动整理规则。
//
// 这些开关直接影响后台扫描的行为，改键名等于改已安装设备的行为，
// 因此键名与默认值都定义在设置仓库里，本文件只读不定义。

@Composable
internal fun IngestionSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_view_config)) {
            SettingsOptionLabel(stringResource(R.string.settings_label_grid_columns))
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(1, 2, 3, 4, 6).forEach { count ->
                    PjmChip(
                        selected = settings.gridSpanCount == count,
                        onClick = {
                            settingsViewModel.updateSetting(Settings.KEY_GRID_SPAN_COUNT, count)
                        },
                        label = count.toString(),
                    )
                }
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_auto_rules)) {
            SettingsSwitch(
                icon = Lucide.Trash2,
                title =
                    stringResource(
                        R.string.setting_auto_delete_original,
                    ),
                description =
                    stringResource(
                        R.string.setting_auto_delete_original_desc,
                    ),
                checked = settings.autoDeleteOriginal,
                onCheckedChange = {
                    settingsViewModel.updateSetting(Settings.KEY_AUTO_DELETE_ORIGINAL, it)
                },
            )
            SettingsSwitch(
                icon = Lucide.FileUp,
                title =
                    stringResource(
                        R.string.settings_title_auto_extract,
                    ),
                description =
                    stringResource(
                        R.string.settings_desc_auto_extract,
                    ),
                checked = settings.isArchiveAutoExtractionEnabled,
                onCheckedChange = {
                    settingsViewModel.updateSetting(Settings.KEY_ARCHIVE_AUTO_EXTRACTION, it)
                },
            )

            // 密码记忆：开关状态存在 SharedPreferences（与密码本体同一个存储）。
            // 用本地状态刷新，因为它不参与 Settings 数据流的整体序列化。
            val composeContext = LocalContext.current
            var rememberPassword by remember { mutableStateOf(ArchivePasswordStore.isEnabled(composeContext)) }
            var savedCount by remember { mutableStateOf(ArchivePasswordStore.size(composeContext)) }
            SettingsSwitch(
                icon = Lucide.KeyRound,
                title = stringResource(R.string.settings_remember_archive_password),
                description =
                    if (rememberPassword) {
                        stringResource(R.string.settings_saved_password_count, savedCount)
                    } else {
                        stringResource(R.string.settings_remember_archive_password_desc)
                    },
                checked = rememberPassword,
                onCheckedChange = { enabled ->
                    rememberPassword = enabled
                    ArchivePasswordStore.setEnabled(composeContext, enabled)
                    savedCount = ArchivePasswordStore.size(composeContext)
                },
            )
            var showPasswordList by remember { mutableStateOf(false) }
            var showClearConfirm by remember { mutableStateOf(false) }
            // 文案在组合期取好：stringResource 只能在 @Composable 上下文调用，
            // 放进 onClick 这类普通 lambda 里编译期就会报错。
            val clearedMsg = stringResource(R.string.toast_saved_password_cleared)
            if (rememberPassword && savedCount > 0) {
                Row(modifier = Modifier.padding(start = PjmSpacing.Normal)) {
                    TextActionButton(
                        text = stringResource(R.string.settings_view_saved_password),
                        onClick = { showPasswordList = true },
                    )
                    // 清空全库密码走危险档（淡红底 + 红字）：与下面二次确认的实心红
                    // （DangerConfirmButton）形成强度递进，并排的两个文字按钮区分不出破坏性
                    DangerActionButton(
                        text = stringResource(R.string.settings_clear_saved_password),
                        onClick = {
                            // 清除不可撤销：必须先弹确认，不能一点就抹掉全库密码。
                            showClearConfirm = true
                        },
                    )
                }
            }
            if (showClearConfirm) {
                PjmAeroDialog(
                    onDismissRequest = { showClearConfirm = false },
                    title = stringResource(R.string.dialog_title_clear_saved_password),
                    icon = { Icon(Lucide.Trash2, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    confirmButton = {
                        // 清掉全库密码不可撤销，确认按钮用实心红（DangerConfirmButton），
                        // 与入口的淡红（DangerActionButton）区分开
                        DangerConfirmButton(
                            text = stringResource(R.string.action_delete),
                            onClick = {
                                ArchivePasswordStore.clear(composeContext)
                                savedCount = 0
                                showClearConfirm = false
                                AppNoticeBus.success(title = clearedMsg)
                            },
                        )
                    },
                    dismissButton = {
                        TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showClearConfirm = false })
                    },
                ) {
                    Text(
                        text = stringResource(R.string.dialog_msg_clear_saved_password, savedCount),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (showPasswordList) {
                SavedPasswordsDialog(
                    entries = ArchivePasswordStore.savedEntries(composeContext),
                    onDismiss = { showPasswordList = false },
                )
            }
        }
        SettingsBottomSpacer()
    }
}
