package com.dhhxfggg.pjm.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.shizuku.EmbeddedPrivilegedIo
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

// 哔哩哔哩缓存导入设置页。
//
// 目录授权走系统文件选择器：不同系统的定制文件管理器对 intent 附加参数
// 的接受度不一致，所以只传最朴素的打开目录请求，由用户自行导航。

/**
 * 已保存的解压密码列表。
 *
 * 只读展示：密码明文可见（本机密钥库解密后才会到这里），但没有任何修改入口 ——
 * 改密码没有意义（下次自动尝试的仍是压缩包真正的那一个），要调整只能清除后重新积累。
 */
@Composable
internal fun SavedPasswordsDialog(
    entries: List<ArchivePasswordStore.SavedEntry>,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_saved_passwords),
        icon = { Icon(Lucide.KeyRound, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        confirmButton = {
            // 只读列表的关闭出口，没有任何实际动作 → 弱化档
            TextActionButton(text = stringResource(R.string.action_confirm), onClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
        ) {
            Text(
                text =
                    if (entries.isEmpty()) {
                        stringResource(R.string.dialog_msg_saved_passwords_empty)
                    } else {
                        stringResource(R.string.dialog_msg_saved_passwords)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Normal),
            )
            entries.forEach { entry ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Tight)) {
                    Text(
                        // 等宽字体：密码常含易混字符（l/1、O/0），比例字体下对不齐也看不清。
                        text = entry.password,
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            if (entry.usedAt > 0L) {
                                stringResource(
                                    R.string.dialog_saved_password_used_at,
                                    FileUtils.formatFileTime(entry.usedAt),
                                )
                            } else {
                                stringResource(R.string.dialog_saved_password_never_used)
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BilibiliSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
    onOpenPicker: () -> Unit,
    onOpenMergedPicker: () -> Unit,
) {
    val context = LocalContext.current
    var showPrivilegedAdbDialog by remember { mutableStateOf(false) }
    // 销毁 SAF 授权的二次确认：不可逆操作必须有确认。
    var showClearAuthConfirm by remember { mutableStateOf(false) }
    // 文案在组合期取好：LocalContext.getString 读出的资源不会跟随语言与配置变化
    // （lint 的 LocalContextResources），下面的回调直接复用这些值。
    val privilegedReadyMsg = stringResource(R.string.toast_privileged_ready_all)
    val privilegedNotRunningMsg = stringResource(R.string.toast_privileged_not_running)
    val authRecordsDestroyedMsg = stringResource(R.string.toast_auth_records_destroyed)
    val copiedMsg = stringResource(R.string.toast_copied_to_clipboard)

    // 检测内置特权服务（shell 身份）是否在线。
    // 轮询只在页面可见（STARTED）时进行：while(true) 在离屏后仍会定时 ping 特权进程，
    // 且没有停止路径；改用 repeatOnLifecycle 后，退到后台即停止。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var privilegedReady by remember { mutableStateOf(false) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                privilegedReady = EmbeddedPrivilegedIo.isAvailable(context)
                delay(3000)
            }
        }
    }
    // 状态变化时用横幅提示（就绪/未运行），不做成按钮。
    var lastPrivilegedReady by remember { mutableStateOf(false) }
    LaunchedEffect(privilegedReady) {
        if (privilegedReady != lastPrivilegedReady) {
            lastPrivilegedReady = privilegedReady
            val msg = if (privilegedReady) privilegedReadyMsg else privilegedNotRunningMsg
            AppNoticeBus.info(title = msg)
        }
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_privileged_access)) {
            // 状态卡（非按钮，仅展示）+ 横幅提示
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair),
                colors =
                    CardDefaults.cardColors(
                        // 就绪用主色；未就绪用淡中性色。
                        // 未就绪**不用** surfaceVariant 全浓度：本页其他卡片都是
                        // 半透明 surface（0.82），一块实心灰在中间会显得像被禁用的控件。
                        // 降到 0.55 后仍是「更中性的一档」，但不跳出这套卡片。
                        containerColor =
                            if (privilegedReady) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            },
                    ),
            ) {
                Row(
                    modifier = Modifier.padding(PjmSpacing.ScreenGutter),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Lucide.ShieldCheck,
                        null,
                        tint = if (privilegedReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(PjmSpacing.Normal))
                    Column {
                        Text(
                            if (privilegedReady) {
                                stringResource(R.string.settings_status_privileged_ready)
                            } else {
                                stringResource(R.string.settings_status_privileged_not_running)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (privilegedReady) {
                                stringResource(R.string.settings_desc_privileged_ready_detail)
                            } else {
                                stringResource(R.string.settings_desc_privileged_not_running_detail)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // 电脑 adb 启动命令（带设备序列号，避免开着模拟器时发错设备）。
            SettingsButton(
                icon = Lucide.Terminal,
                title = stringResource(R.string.settings_title_adb_start_service),
                description = stringResource(R.string.settings_desc_adb_start_service),
                onClick = {
                    EmbeddedPrivilegedIo.prepareStartScript(context)
                    showPrivilegedAdbDialog = true
                },
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_data_access)) {
            // 导入未合并视频（选择目录，识别并合并 B站分离的 m4s 音视频）。
            SettingsButton(
                icon = Lucide.FolderDown,
                title = stringResource(R.string.settings_title_import_unmerged),
                description = stringResource(R.string.settings_desc_import_unmerged),
                onClick = onOpenPicker,
            )
            SettingsButton(
                icon = Lucide.Clapperboard,
                title = stringResource(R.string.settings_title_bili_merged_import),
                description = stringResource(R.string.settings_desc_bili_merged_import),
                onClick = onOpenMergedPicker,
            )
            // 销毁授权是**不可逆**操作：必须有二次确认，
            // 不能挂在某一行长按上——长按误触就会丢掉全部 SAF 授权。
            // 所以做成独立按钮 + 明确确认框。
            SettingsButton(
                icon = Lucide.Eraser,
                title = stringResource(R.string.settings_title_clear_bili_auth),
                description = stringResource(R.string.settings_desc_clear_bili_auth),
                onClick = { showClearAuthConfirm = true },
                accent = PresetRose,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_post_process)) {
            // 未合并与已合并视频共用一个自动删除开关，导入后统一删除源文件。
            SettingsSwitch(
                icon = Lucide.Eraser,
                title = stringResource(R.string.settings_title_bili_auto_delete),
                description = stringResource(R.string.settings_desc_bili_auto_delete),
                checked = settings.biliAutoDelete,
                onCheckedChange = { checked ->
                    // 两个存储键同步写入，保证未合并与已合并两条导入路径行为一致。
                    settingsViewModel.updateSetting(Settings.KEY_BILI_AUTO_DELETE, checked)
                    settingsViewModel.updateSetting(Settings.KEY_BILI_MERGED_AUTO_DELETE, checked)
                },
            )
        }
        SettingsBottomSpacer()
    }

    // 电脑 adb 启动内置特权服务的命令对话框（命令带设备序列号，避免多设备时发错目标）。

    if (showClearAuthConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showClearAuthConfirm = false },
            title = stringResource(R.string.dialog_title_clear_bili_auth),
            icon = { Icon(Lucide.Eraser, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            confirmButton = {
                // 销毁全部 SAF 授权不可恢复：确认按钮用实心红（DangerConfirmButton），
                // 与入口的淡红（DangerActionButton，见上方「清除 B 站授权」）形成强度递进
                DangerConfirmButton(
                    text = stringResource(R.string.action_confirm_delete),
                    onClick = {
                        showClearAuthConfirm = false
                        // 真正销毁：释放全部持久化授权并清掉 B 站根目录设置。
                        context.contentResolver.persistedUriPermissions.forEach {
                            try {
                                context.contentResolver.releasePersistableUriPermission(
                                    it.uri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                )
                            } catch (_: Exception) {
                            }
                        }
                        settingsViewModel.updateSetting(Settings.KEY_BILI_ROOT_URI, null)
                        AppNoticeBus.success(title = authRecordsDestroyedMsg)
                    },
                )
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showClearAuthConfirm = false }) },
        ) {
            Text(stringResource(R.string.dialog_msg_clear_bili_auth), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (showPrivilegedAdbDialog) {
        // 先弹窗、再算命令：取设备序列号要走系统调用，不能拖慢弹窗第一帧。
        // 空串有两种完全不同的原因：外部存储不可用，或运行在工作资料/其他用户下。
        // 一起算出来，UI 才能给出正确指引（后者只能改用 Shizuku）。
        val adbState by produceState(initialValue = "" to false) {
            value =
                withContext(Dispatchers.IO) {
                    val command = EmbeddedPrivilegedIo.getStartCommand(context)
                    command to !EmbeddedPrivilegedIo.isPrimaryUser(context)
                }
        }
        val adbCommand = adbState.first
        val adbCommandSecondaryUser = adbState.second
        PjmAeroDialog(
            onDismissRequest = { showPrivilegedAdbDialog = false },
            title = stringResource(R.string.settings_title_adb_start_service_dialog),
            confirmButton = {
                // 这份弹窗只有一个真实动作（复制命令），取消由 dismissButton 承担 → 主操作档
                PrimaryActionButton(
                    text = stringResource(R.string.action_copy_command),
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("pjm_start", adbCommand))
                        showPrivilegedAdbDialog = false
                        AppNoticeBus.info(title = copiedMsg)
                    },
                    enabled = adbCommand.isNotEmpty(),
                )
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showPrivilegedAdbDialog = false }) },
        ) {
            Column {
                Text(stringResource(R.string.dialog_label_steps), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(PjmSpacing.Hair))
                Text(stringResource(R.string.dialog_msg_adb_steps), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(PjmSpacing.Normal))
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(
                                MaterialTheme.shapes.medium,
                            ).background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(PjmSpacing.Normal),
                ) {
                    if (adbCommand.isEmpty()) {
                        // getStartCommand 返回空串：直接显示空白框会让用户以为「命令还没加载完」
                        // 而一直等，必须明确说明失败原因，并区分两种成因。
                        Text(
                            stringResource(
                                if (adbCommandSecondaryUser) {
                                    R.string.dialog_msg_adb_command_secondary_user
                                } else {
                                    R.string.dialog_msg_adb_command_unavailable
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Text(adbCommand, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
                Spacer(Modifier.height(PjmSpacing.Small))
                Text(
                    stringResource(R.string.dialog_msg_adb_multi_device_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
