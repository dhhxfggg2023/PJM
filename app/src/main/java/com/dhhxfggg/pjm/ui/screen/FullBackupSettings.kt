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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.content.FileProvider
import com.composables.icons.lucide.Download
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Upload
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.backup.AppRestarter
import com.dhhxfggg.pjm.domain.backup.BackupRestoreEngine
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 全量备份页面状态（单一事实来源；所有弹窗由它驱动）。 */
internal data class FullBackupUiState(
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

/** Hilt EntryPoint：全量恢复必须用生产同一个 Hilt `AppDatabase` 单例。 */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface FullBackupEntryPoint {
    fun appDatabase(): AppDatabase
}

/**
 * 全量备份与恢复二级页（设置列表 → 「全量数据备份与恢复」）。
 */
@Composable
internal fun FullBackupSettingsPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(FullBackupUiState()) }

    val exportSuccess = stringResource(R.string.pjm_backup_export_success)
    val shareTitle = stringResource(R.string.pjm_backup_share_chooser_title)
    val badPassMsg = stringResource(R.string.pjm_backup_verify_failed_bad_pass)
    val invalidFmt = stringResource(R.string.pjm_backup_verify_failed_invalid)
    val restoreFailFmt = stringResource(R.string.pjm_backup_restore_failed)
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
                val label =
                    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: uri.lastPathSegment.orEmpty()
                state = FullBackupUiState(mode = FullBackupUiState.Mode.RESTORE_PASSWORD, pendingUri = uri, pendingUriLabel = label)
            }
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
                onClick = {
                    if (!state.busy) state = FullBackupUiState(mode = FullBackupUiState.Mode.EXPORT_PASSWORD)
                },
            )
            SettingsButton(
                icon = Lucide.Upload,
                title = stringResource(R.string.pjm_backup_restore_action),
                description = stringResource(R.string.pjm_backup_restore_desc),
                onClick = {
                    if (!state.busy) restorePicker.launch(arrayOf("application/octet-stream", "*/*"))
                },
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
        onExportPasswordChange = { state = state.copy(exportPassword = it) },
        onExportConfirmPasswordChange = { state = state.copy(exportConfirmPassword = it) },
        onIncludeCredentialsChange = { state = state.copy(includeCredentials = it) },
        onStartExport = { pass, cred ->
            val chars = pass.toCharArray()
            val label = "pjm-full-" + System.currentTimeMillis() + ".pjmbak"
            state = state.copy(mode = FullBackupUiState.Mode.WORKING, busy = true, errorMessage = null)
            scope.launch {
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val db = EntryPointAccessors.fromApplication(context.applicationContext, FullBackupEntryPoint::class.java).appDatabase()
                            val dir = File(context.cacheDir, "encrypted_exports").apply { mkdirs() }
                            dir.listFiles()?.filter { it.name.endsWith(".pjmbak") }?.forEach { it.delete() }
                            val out = File(dir, label)
                            BackupRestoreEngine.createEncryptedBackup(context, db, out, chars, includeCredentials = cred)
                            out
                        }
                    }
                chars.fill('\u0000')
                result.fold(
                    onSuccess = { file ->
                        state = FullBackupUiState()
                        AppNoticeBus.info(title = exportSuccess)
                        shareBackupFile(file)
                    },
                    onFailure = { e ->
                        state = FullBackupUiState(errorMessage = e.message ?: badPassMsg)
                    },
                )
            }
        },
        onPickRestoreFile = { restorePicker.launch(arrayOf("*/*")) },
        onRestorePasswordChange = { state = state.copy(restorePassword = it) },
        onVerifyRestorePassword = {
            val uri = state.pendingUri ?: return@FullBackupDialogs
            val chars = state.restorePassword.toCharArray()
            state = state.copy(busy = true, errorMessage = null)
            scope.launch {
                val res =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val tmpDir = context.getDir("s", 0)
                            val tmp = File(tmpDir, "in_${System.nanoTime() % 1_000_000}.pjmbak")
                            try {
                                context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                                    ?: throw java.io.IOException("cannot read uri")
                                val manifest = BackupRestoreEngine.inspectEncryptedBackup(context, tmp, chars)
                                manifest
                            } finally {
                                tmp.delete()
                            }
                        }
                    }
                chars.fill('\u0000')
                res.fold(
                    onSuccess = { m ->
                        state = state.copy(mode = FullBackupUiState.Mode.RESTORE_CONFIRM, verifiedCounts = m.counts, busy = false, errorMessage = null)
                    },
                    onFailure = { e ->
                        val msg =
                            if (e is BackupRestoreEngine.InvalidBackupException && e.message?.contains("口令错误") == true) {
                                badPassMsg
                            } else {
                                invalidFmt.format(e.message ?: e.javaClass.simpleName)
                            }
                        state = state.copy(mode = FullBackupUiState.Mode.RESTORE_PASSWORD, busy = false, errorMessage = msg)
                    },
                )
            }
        },
        onConfirmRestore = {
            val uri = state.pendingUri ?: return@FullBackupDialogs
            val chars = state.restorePassword.toCharArray()
            state = state.copy(mode = FullBackupUiState.Mode.WORKING, busy = true, errorMessage = null)
            scope.launch {
                val res =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val tmpDir = context.getDir("s", 0)
                            val tmp = File(tmpDir, "r_${System.nanoTime() % 1_000_000}.pjmbak")
                            try {
                                context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                                    ?: throw java.io.IOException("cannot read uri")
                                val entry = EntryPointAccessors.fromApplication(context.applicationContext, FullBackupEntryPoint::class.java)
                                val db = entry.appDatabase()
                                val liveFile = context.getDatabasePath("pjm_app_database")
                                BackupRestoreEngine.restoreEncryptedBackup(
                                    context = context,
                                    source = tmp,
                                    password = chars,
                                    closeLiveDatabase = { runCatching { db.close() } },
                                    reopenLiveDatabase = {
                                        // 新库句柄只供恢复器做 integrity/version 复核；成功后进程立即重启
                                        androidx.room.Room
                                            .databaseBuilder(context.applicationContext, AppDatabase::class.java, liveFile.absolutePath)
                                            .addMigrations(*AppDatabase.MIGRATIONS)
                                            .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                                            .build()
                                    },
                                    databaseFile = liveFile,
                                )
                            } finally {
                                tmp.delete()
                            }
                        }
                    }
                chars.fill('\u0000')
                res.fold(
                    onSuccess = {
                        state = FullBackupUiState()
                        // 数据库已替换并关闭旧实例；立即重启进程加载新数据与干净单例
                        AppRestarter.restartAfterRestore(context)
                    },
                    onFailure = { e ->
                        state = FullBackupUiState(errorMessage = restoreFailFmt.format(e.message ?: e.javaClass.simpleName))
                        // 回滚已经重新打开了库；同样重启确保所有单例与 DataStore 状态干净
                        AppRestarter.restartAfterRestore(context)
                    },
                )
            }
        },
        onDismiss = { if (!state.busy) state = FullBackupUiState() },
    )
}

/** 无状态弹窗：便于组合测试直接驱动所有分支。 */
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
