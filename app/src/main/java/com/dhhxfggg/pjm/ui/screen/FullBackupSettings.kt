@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.Download
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Upload
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.FullBackupViewModel
import java.io.File

/** 全量备份页面状态（单一事实来源；所有弹窗由它驱动）。 */
data class FullBackupUiState(
    val mode: Mode = Mode.IDLE,
    val exportPassword: String = "",
    val exportConfirmPassword: String = "",
    val includeCredentials: Boolean = false,
    val restorePassword: String = "",
    val pendingUri: Uri? = null,
    val pendingUriLabel: String = "",
    val verifiedCounts: Map<String, Int> = emptyMap(),
    val errorMessage: String? = null,
    val busy: Boolean = false,
) {
    enum class Mode {
        IDLE,
        EXPORT_PASSWORD,
        RESTORE_PASSWORD,
        RESTORE_CONFIRM,
        WORKING,
    }
}

/**
 * 全量备份与恢复二级页（设置列表 → 「全量数据备份与恢复」）。
 * 页面只负责文件选择/分享与状态呈现；加密、校验、恢复与数据库句柄均有 ViewModel 承担。
 */
@Composable
internal fun FullBackupSettingsPage(viewModel: FullBackupViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val exportSuccess = stringResource(R.string.pjm_backup_export_success)
    val shareTitle = stringResource(R.string.pjm_backup_share_chooser_title)
    val workingExportMsg = stringResource(R.string.pjm_backup_export_working)

    fun shareBackupFile(file: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        runCatching { context.startActivity(Intent.createChooser(send, shareTitle)) }
            .onFailure { AppNoticeBus.warning(title = it.message ?: exportSuccess) }
    }

    val restorePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                viewModel.onRestoreFilePicked(uri)
            }
        }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        viewModel.onExportReady = { shareBackupFile(it) }
        viewModel.onPickRestoreRequested = { restorePicker.launch(arrayOf("application/octet-stream", "*/*")) }
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.pjm_backup_section_scope)) {
            Text(
                text = stringResource(R.string.pjm_backup_scope_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.Small, vertical = PjmSpacing.Small),
            )
        }
        SettingsCategory(title = stringResource(R.string.pjm_backup_entry_title)) {
            SettingsButton(
                icon = Lucide.Download,
                title = stringResource(R.string.pjm_backup_create_action),
                description = stringResource(R.string.pjm_backup_create_desc),
                onClick = { viewModel.openExportDialog() },
            )
            SettingsButton(
                icon = Lucide.Upload,
                title = stringResource(R.string.pjm_backup_restore_action),
                description = stringResource(R.string.pjm_backup_restore_desc),
                onClick = { viewModel.requestPickRestoreFile() },
            )
            state.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Small, vertical = PjmSpacing.Tight),
                )
            }
            if (state.busy) {
                Text(
                    text = workingExportMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Small, vertical = PjmSpacing.Tight),
                )
            }
            Spacer(Modifier.height(PjmSpacing.Small))
        }
        SettingsBottomSpacer()
    }

    FullBackupDialogs(
        state = state,
        onExportPasswordChange = viewModel::onExportPasswordChange,
        onExportConfirmPasswordChange = viewModel::onExportConfirmPasswordChange,
        onIncludeCredentialsChange = viewModel::onIncludeCredentialsChange,
        onStartExport = { _, _ -> viewModel.startExport() },
        onPickRestoreFile = { viewModel.requestPickRestoreFile() },
        onRestorePasswordChange = viewModel::onRestorePasswordChange,
        onVerifyRestorePassword = viewModel::verifyRestorePassword,
        onConfirmRestore = viewModel::confirmRestore,
        onDismiss = viewModel::dismiss,
    )
}

@Composable
internal fun FullBackupDialogs(
    state: FullBackupUiState,
    onExportPasswordChange: (String) -> Unit,
    onExportConfirmPasswordChange: (String) -> Unit,
    onStartExport: (password: String, includeCredentials: Boolean) -> Unit,
    onPickRestoreFile: () -> Unit,
    onRestorePasswordChange: (String) -> Unit,
    onVerifyRestorePassword: () -> Unit,
    onConfirmRestore: () -> Unit,
    onIncludeCredentialsChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    when (state.mode) {
        FullBackupUiState.Mode.EXPORT_PASSWORD -> {
            val mismatch = state.exportConfirmPassword.isNotEmpty() && state.exportPassword != state.exportConfirmPassword
            val canStart = state.exportPassword.length >= 6 && state.exportPassword == state.exportConfirmPassword
            PjmAeroDialog(
                onDismissRequest = onDismiss,
                title = stringResource(R.string.pjm_backup_export_title),
                confirmButton = {
                    PrimaryActionButton(
                        text = stringResource(R.string.pjm_backup_export_start),
                        enabled = canStart,
                        onClick = { onStartExport(state.exportPassword, state.includeCredentials) },
                    )
                },
                dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    PjmTextField(
                        value = state.exportPassword,
                        onValueChange = onExportPasswordChange,
                        label = stringResource(R.string.pjm_backup_password_label),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(PjmSpacing.Small))
                    PjmTextField(
                        value = state.exportConfirmPassword,
                        onValueChange = onExportConfirmPasswordChange,
                        label = stringResource(R.string.pjm_backup_password_confirm_label),
                        supportingText =
                            when {
                                mismatch -> stringResource(R.string.pjm_backup_password_mismatch)
                                state.exportPassword.isNotEmpty() && state.exportPassword.length < 6 -> stringResource(R.string.pjm_backup_password_too_short)
                                else -> null
                            },
                        singleLine = true,
                        isError = mismatch,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(PjmSpacing.Small))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.pjm_backup_include_credentials),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        PjmSwitch(checked = state.includeCredentials, onCheckedChange = onIncludeCredentialsChange)
                    }
                }
            }
        }

        FullBackupUiState.Mode.RESTORE_PASSWORD -> {
            PjmAeroDialog(
                onDismissRequest = onDismiss,
                title = stringResource(R.string.pjm_backup_restore_password_title),
                confirmButton = {
                    PrimaryActionButton(
                        text = stringResource(R.string.pjm_backup_verify_action),
                        enabled = state.restorePassword.length >= 6 && !state.busy,
                        onClick = onVerifyRestorePassword,
                    )
                },
                dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(text = state.pendingUriLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(PjmSpacing.Small))
                    PjmTextField(
                        value = state.restorePassword,
                        onValueChange = onRestorePasswordChange,
                        label = stringResource(R.string.pjm_backup_restore_password_label),
                        supportingText = state.errorMessage ?: if (state.busy) stringResource(R.string.pjm_backup_verifying) else null,
                        isError = state.errorMessage != null,
                        singleLine = true,
                        enabled = !state.busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        FullBackupUiState.Mode.RESTORE_CONFIRM -> {
            PjmAeroDialog(
                onDismissRequest = onDismiss,
                title = stringResource(R.string.pjm_backup_confirm_restore_title),
                confirmButton = {
                    PrimaryActionButton(
                        text = stringResource(R.string.pjm_backup_confirm_restore_action),
                        onClick = onConfirmRestore,
                    )
                },
                dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
            ) {
                Text(
                    text =
                        stringResource(
                            R.string.pjm_backup_confirm_restore_message,
                            state.verifiedCounts["memoryHot"] ?: 0,
                            state.verifiedCounts["memoryArchive"] ?: 0,
                            state.verifiedCounts["providers"] ?: 0,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        else -> Unit
    }
}
