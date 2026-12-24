package com.dhhxfggg.pjm.ui.screen

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.ShieldAlert
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CacheCleanup
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.IntegrityReport
import com.dhhxfggg.pjm.domain.util.PermissionManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UpdateChecker
import com.dhhxfggg.pjm.domain.util.UpdateController
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmDuplicateCompareDialog
import com.dhhxfggg.pjm.ui.component.PjmFolderPickerDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.RandomShareMode
import com.dhhxfggg.pjm.ui.viewmodel.RepairOutcome
import com.dhhxfggg.pjm.ui.viewmodel.SettingsUiState
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置页的全局对话框宿主：目录授权说明、文件夹选择器、恢复出厂确认、随机分享、
 * 更新检查、完整性检查/修复与结果回执。
 *
 * 从 SettingsScreen 拆出；显示状态仍由 SettingsScreen 的 remember 持有，
 * 这里只按状态渲染并把用户动作回调回去，避免把弹窗堆在页面编排里。
 */

@Composable
internal fun BiliAuthExplanationDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onGoGrant: () -> Unit,
) {
    if (!visible) return
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_dir_auth),
        icon = { Icon(Lucide.ShieldAlert, null, tint = MaterialTheme.colorScheme.primary) },
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_goto_grant),
                onClick = onGoGrant,
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Column {
            Text(
                stringResource(R.string.dialog_label_auth_steps),
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(PjmSpacing.Small))
            Text(stringResource(R.string.dialog_msg_auth_steps), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(PjmSpacing.Small))
            Text(
                stringResource(R.string.dialog_msg_auth_restriction),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun SettingsFolderPickerHosts(
    showPjmFolderPicker: Boolean,
    showMergedFolderPicker: Boolean,
    lastSafTreeUri: Uri?,
    onDismissPjm: () -> Unit,
    onSelectedPjm: (Uri) -> Unit,
    onRequestSafPjm: (String?) -> Unit,
    onDismissMerged: () -> Unit,
    onSelectedMerged: (Uri) -> Unit,
    onRequestSafMerged: (String?) -> Unit,
) {
    val context = LocalContext.current
    if (showPjmFolderPicker) {
        PjmFolderPickerDialog(
            onDismiss = onDismissPjm,
            extraTreeUri = lastSafTreeUri,
            onFolderSelected = onSelectedPjm,
            onRequestSafAuth = onRequestSafPjm,
            onRequestAllFilesAccess = { PermissionManager.openAllFilesAccessSettings(context) },
        )
    }
    if (showMergedFolderPicker) {
        PjmFolderPickerDialog(
            onDismiss = onDismissMerged,
            extraTreeUri = lastSafTreeUri,
            onFolderSelected = onSelectedMerged,
            onRequestSafAuth = onRequestSafMerged,
            onRequestAllFilesAccess = { PermissionManager.openAllFilesAccessSettings(context) },
        )
    }
}

/** 恢复出厂设置：在 IO 线程执行并同步进度条，回调式确认真实成败。 */
internal fun performFactoryReset(
    scope: CoroutineScope,
    settingsViewModel: SettingsViewModel,
    resettingMsg: String,
    resetDoneMsg: String,
) {
    scope.launch(CabinetManager.PjmDispatchers.IO) {
        // 同一任务防连点，不同任务可并发
        if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_RESET)) return@launch
        try {
            CabinetManager.updateProgress(
                0.5f,
                resettingMsg,
                taskId = CabinetManager.TASK_RESET,
            )
            // 用回调拿真实成败：resetAllSettings 内部是另一个协程，
            // 直接顺序执行会在它还没跑完时就报「完成」，失败时更会
            // 先弹「已重置」再弹「重置失败」。
            val succeeded = kotlinx.coroutines.CompletableDeferred<Boolean>()
            settingsViewModel.resetAllSettings { ok -> succeeded.complete(ok) }
            val ok = succeeded.await()
            if (ok) {
                CabinetManager.updateProgress(
                    1f,
                    resetDoneMsg,
                    taskId = CabinetManager.TASK_RESET,
                )
                delay(1200)
                CabinetManager.clearProgress(CabinetManager.TASK_RESET)
            } else {
                CabinetManager.clearProgress(CabinetManager.TASK_RESET)
            }
        } finally {
            CabinetManager.endOperation(CabinetManager.TASK_RESET)
        }
    }
}

/**
 * 按清缓存的真实结果给出提示：有失败时如实说明释放了多少、多少项没删掉；什么都没删时
 * 不冒充成功。资源文案在这里用 [Context.getString] 取（非 Composable 函数，不受
 * LocalContext 配置感知限制；调用方仍应传主线程可用的 Context）。
 */
internal fun notifyCacheCleanupResult(
    context: Context,
    result: CacheCleanup.Result?,
    systemCleanedMsg: String,
) {
    when {
        result == null -> AppNoticeBus.warning(title = systemCleanedMsg)
        result.failedNames.isNotEmpty() ->
            AppNoticeBus.warning(
                title =
                    context.getString(
                        R.string.toast_cache_cleanup_failed,
                        FileUtils.formatFileSize(result.freedBytes),
                        result.failedNames.size,
                    ),
            )
        result.freedBytes == 0L -> AppNoticeBus.info(title = context.getString(R.string.toast_cache_nothing_to_clean))
        else ->
            AppNoticeBus.success(
                title = context.getString(R.string.toast_cache_freed, FileUtils.formatFileSize(result.freedBytes)),
            )
    }
}

/**
 * 真正执行清日志：在 IO 线程调用 [PjmLogger.clear]，按实际删除结果显示不同提示。
 *
 * 失败如实告知（不再无论成败都弹「日志已清除」），完成后通过 [onDone] 让诊断页重算占用。
 */
internal fun clearLogs(
    scope: CoroutineScope,
    context: Context,
    clearedMsg: String,
    onDone: () -> Unit,
) {
    scope.launch(CabinetManager.PjmDispatchers.IO) {
        // 同一任务防连点，不同任务可并发
        if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_CLEAR_LOGS)) return@launch
        try {
            // 清日志是秒级短任务，只发一条提示，不挂进度卡（否则和提示条在 TopCenter 重叠）。
            // 失败只写 logcat，不走 PjmLogger：logger 本身就是被清对象，且刚清完又写回一条
            // 会让占用看起来没有归零；用户侧由下面的 AppNoticeBus 如实告知结果。
            val result = runCatching { PjmLogger.clear() }.getOrNull()
            if (result == null) Log.e("SettingsScreen", "clear logs failed")
            withContext(Dispatchers.Main) {
                when {
                    result == null -> AppNoticeBus.warning(title = context.getString(R.string.status_logs_clear_failed))
                    result.failedNames.isNotEmpty() -> AppNoticeBus.warning(title = context.getString(R.string.status_logs_clear_failed))
                    result.freedBytes == 0L -> AppNoticeBus.info(title = context.getString(R.string.status_logs_clear_nothing))
                    else -> AppNoticeBus.success(title = clearedMsg)
                }
                onDone()
            }
        } finally {
            CabinetManager.endOperation(CabinetManager.TASK_CLEAR_LOGS)
        }
    }
}

/**
 * 清日志前的轻量确认：不阻止用户清，只避免误触丢掉当次现场，并提示可先导出。
 */
@Composable
internal fun ClearLogsConfirmDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!visible) return
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_clear_logs_confirm),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_clear_logs_confirm),
                onClick = onConfirm,
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Text(stringResource(R.string.dialog_msg_clear_logs_confirm), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun FactoryResetConfirmDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!visible) return
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_factory_reset_confirm),
        confirmButton = {
            // 恢复出厂设置是二次确认对话框里的**危险确认**：实心红，
            // 与入口的淡红（DangerActionButton）形成强度递进。
            DangerConfirmButton(
                text = stringResource(R.string.action_confirm_reset),
                onClick = onConfirm,
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Text(stringResource(R.string.dialog_msg_factory_reset_confirm), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun RandomShareDialog(
    visible: Boolean,
    activity: Activity?,
    settingsViewModel: SettingsViewModel,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    var count by remember { mutableStateOf(10) }
    var shareMode by remember { mutableStateOf(RandomShareMode.PACKAGE_PJM) }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_random_share),
        confirmButton = {
            // 随机分享的「开始」是这个弹窗唯一的前进动作
            PrimaryActionButton(
                text = stringResource(R.string.action_start_random),
                onClick = {
                    onDismiss()
                    when (shareMode) {
                        RandomShareMode.PACKAGE_PJM -> settingsViewModel.randomPickAndEncrypt(count)
                        RandomShareMode.DIRECT_FILES ->
                            settingsViewModel.randomPickForDirectShare(count) { result ->
                                shareRandomPickedFiles(activity, result.paths, result.skipped)
                            }
                    }
                },
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.dialog_msg_random_share), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(PjmSpacing.ScreenGutter))
            Text(stringResource(R.string.label_random_mode), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(PjmSpacing.Small))
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = shareMode == RandomShareMode.PACKAGE_PJM,
                    onClick = { shareMode = RandomShareMode.PACKAGE_PJM },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) { Text(stringResource(R.string.mode_random_package)) }
                SegmentedButton(
                    selected = shareMode == RandomShareMode.DIRECT_FILES,
                    onClick = { shareMode = RandomShareMode.DIRECT_FILES },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) { Text(stringResource(R.string.mode_random_direct)) }
            }
            Spacer(Modifier.height(PjmSpacing.Tight))
            Text(
                text =
                    stringResource(
                        if (shareMode == RandomShareMode.PACKAGE_PJM) {
                            R.string.hint_random_package
                        } else {
                            R.string.hint_random_direct
                        },
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.ScreenGutter))
            Text(stringResource(R.string.label_random_count), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(PjmSpacing.Small))
            // 常用数量快捷选择：横向可滚动，避免 UI 缩放或窄屏时 chips 溢出挤压
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
            ) {
                listOf(5, 10, 20, 50).forEach { n ->
                    PjmChip(
                        selected = count == n,
                        onClick = { count = n },
                        label = stringResource(R.string.label_unit_count, n),
                    )
                }
            }
            Spacer(Modifier.height(PjmSpacing.Normal))
            // 数量输入
            PjmTextField(
                value = count.toString(),
                onValueChange = { input ->
                    count = input
                        .filter { it.isDigit() }
                        .take(3)
                        .toIntOrNull()
                        ?.coerceIn(1, SettingsViewModel.MAX_RANDOM_PICK) ?: count
                },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.label_random_count),
                singleLine = true,
                keyboardOptions =
                    androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                    ),
            )
        }
    }
}

/** 检查更新弹窗：一个弹窗贯穿「检查中 → 结果」两个阶段。 */
@Composable
internal fun SettingsUpdateDialogHost(
    showUpdateDialog: Boolean,
    checking: Boolean,
    result: UpdateChecker.CheckResult?,
    onDismissRequest: () -> Unit,
    onDownload: (UpdateChecker.CheckResult.UpdateAvailable) -> Unit,
    onClose: () -> Unit,
) {
    if (showUpdateDialog) {
        UpdateCheckDialog(
            checking = checking,
            result = result,
            onDismissRequest = onDismissRequest,
            onDownload = onDownload,
            onClose = onClose,
        )
    }
}

/** 应用内下载进度与失败引导（状态由进程级 UpdateController 持有）。 */
@Composable
internal fun SettingsUpdateDownloadDialogs() {
    val progress by UpdateController.downloadProgress.collectAsStateWithLifecycle()
    val message by UpdateController.message.collectAsStateWithLifecycle()
    progress?.let { UpdateDownloadProgressDialog(progress = it) }
    message?.let { UpdateDownloadFailedDialog(message = it) }
}

/** 完整性检查结果/失败提示与修复、补指纹动作。 */
@Composable
internal fun SettingsIntegrityDialogHost(
    integrityResults: IntegrityReport?,
    integrityFailureRes: Int?,
    settingsViewModel: SettingsViewModel,
    onResultsChange: (IntegrityReport?) -> Unit,
    onFailureResChange: (Int?) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    integrityFailureRes?.let { res ->
        IntegrityFailedDialog(message = stringResource(res), onDismiss = { onFailureResChange(null) })
    }
    integrityResults?.let { results ->
        IntegrityResultDialog(
            results = results,
            onRepair = {
                onResultsChange(null)
                settingsViewModel.repairAndRecheckIntegrity { outcome ->
                    when (outcome) {
                        is RepairOutcome.Done -> {
                            onFailureResChange(null)
                            onResultsChange(outcome.results)
                        }
                        // 两种没跑成要分开说：用户据此决定是「等一会儿再点」
                        // 还是「换个办法（看日志 / 腾空间）」，混成一句只能反复点。
                        RepairOutcome.Failed -> onFailureResChange(R.string.msg_integrity_repair_failed)
                        RepairOutcome.CheckFailed -> onFailureResChange(R.string.msg_integrity_failed)
                    }
                }
            },
            onComputeFingerprints = {
                onResultsChange(null)
                settingsViewModel.computeMissingHashes { ok, failed ->
                    notifyFingerprintsComputed(context, ok, failed)
                    // 补完立刻重查：让用户直接看到「还有多少没覆盖」，
                    // 而不是自己去再点一次「检查完整性」。
                    settingsViewModel.checkIntegrity { recheck ->
                        if (recheck == null) {
                            onFailureResChange(R.string.msg_integrity_failed)
                        } else {
                            onFailureResChange(null)
                            onResultsChange(recheck)
                        }
                    }
                }
            },
            onDismiss = { onResultsChange(null) },
        )
    }
}

/** 查重、B 站扫描/合并结果回执弹窗。 */
@Composable
internal fun SettingsResultDialogHost(
    uiState: SettingsUiState,
    settingsViewModel: SettingsViewModel,
) {
    val duplicateGroups = uiState.duplicateFiles
    val noDuplicatesMsg = stringResource(R.string.toast_no_duplicates)
    // 副作用必须移出组合函数体：组合是可重入、可丢弃的，若在组合期 Toast 并写状态，
    // 状态传播回来之前每次重组都会再弹一次；组合期写本组合读取的状态同样属于 Compose 禁忌，
    // 可能引发额外的重组循环。
    LaunchedEffect(duplicateGroups) {
        if (duplicateGroups != null && duplicateGroups.isEmpty()) {
            AppNoticeBus.info(title = noDuplicatesMsg)
            settingsViewModel.clearDuplicateState()
        }
    }
    duplicateGroups?.let { groups ->
        if (groups.isNotEmpty()) {
            // 对比确认弹窗：每行两张并排展示，确认无误后再勾选删除
            PjmDuplicateCompareDialog(
                groups = groups,
                onDismiss = { settingsViewModel.clearDuplicateState() },
                onConfirm = { selected -> settingsViewModel.performDeleteDuplicates(selected) },
            )
        }
    }
    uiState.biliItems?.let { items ->
        BiliScanResultDialog(items = items, onDismiss = { settingsViewModel.clearBiliState() }, onConfirm = { selected ->
            settingsViewModel.importBiliItems(selected)
        })
    }
    uiState.biliMergedVideos?.let { items ->
        BiliMergedResultDialog(items = items, onDismiss = { settingsViewModel.clearBiliMergedState() }, onConfirm = { selected ->
            settingsViewModel.importBiliMergedVideos(selected)
        })
    }
}
