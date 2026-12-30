package com.dhhxfggg.pjm.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.backup.AppRestarter
import com.dhhxfggg.pjm.domain.backup.BackupReminderPolicy
import com.dhhxfggg.pjm.domain.backup.BackupRestoreEngine
import com.dhhxfggg.pjm.domain.backup.LiveDatabaseHandle
import com.dhhxfggg.pjm.domain.backup.RestoreFailureReason
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.SettingsManager
import com.dhhxfggg.pjm.ui.screen.FullBackupUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/** 全量备份/恢复的状态机与后台执行：UI 只负责展示与结果回调，不直接碰数据库句柄。 */
@HiltViewModel
class FullBackupViewModel
    @Inject
    constructor(
        @ApplicationContext private val appContext: Context,
        private val database: AppDatabase,
        private val settingsManager: SettingsManager,
    ) : ViewModel() {
        private val _state = MutableStateFlow(FullBackupUiState())
        val state = _state.asStateFlow()

        /** 导出成功后的文件分享回调（由页面注入，避免 ViewModel 持有 Activity Context）。 */
        var onExportReady: ((File) -> Unit)? = null

        /** 选文件回调返回后交给页面启动系统文件选择器。 */
        var onPickRestoreRequested: (() -> Unit)? = null

        fun onExportPasswordChange(value: String) = _state.update { it.copy(exportPassword = value) }

        fun onExportConfirmPasswordChange(value: String) = _state.update { it.copy(exportConfirmPassword = value) }

        fun onIncludeCredentialsChange(value: Boolean) = _state.update { it.copy(includeCredentials = value) }

        fun onRestorePasswordChange(value: String) = _state.update { it.copy(restorePassword = value) }

        fun dismiss() {
            if (!_state.value.busy) _state.value = FullBackupUiState()
        }

        fun openExportDialog() {
            if (!_state.value.busy) _state.value = FullBackupUiState(mode = FullBackupUiState.Mode.EXPORT_PASSWORD)
        }

        fun requestPickRestoreFile() {
            if (!_state.value.busy) onPickRestoreRequested?.invoke()
        }

        fun onRestoreFilePicked(uri: Uri) {
            viewModelScope.launch {
                val label = withContext(Dispatchers.IO) { resolveDisplayName(uri) }
                _state.value = FullBackupUiState(mode = FullBackupUiState.Mode.RESTORE_PASSWORD, pendingUri = uri, pendingUriLabel = label)
            }
        }

        fun startExport() {
            val pass = _state.value.exportPassword
            val includeCredentials = _state.value.includeCredentials
            if (pass.length < 6 || pass != _state.value.exportConfirmPassword) return
            _state.update { it.copy(mode = FullBackupUiState.Mode.WORKING, busy = true, errorMessage = null) }
            val chars = pass.toCharArray()
            viewModelScope.launch {
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = File(appContext.cacheDir, "encrypted_exports").apply { mkdirs() }
                            dir.listFiles()?.filter { it.name.endsWith(".pjmbak") }?.forEach { it.delete() }
                            val out = File(dir, "pjm-full-" + System.currentTimeMillis() + ".pjmbak")
                            BackupRestoreEngine.createEncryptedBackup(appContext, database, out, chars, includeCredentials = includeCredentials)
                            out
                        }
                    }
                chars.fill('\u0000')
                result.fold(
                    onSuccess = { file ->
                        _state.value = FullBackupUiState()
                        runCatching {
                            val count = database.agentDao().activeFileCount()
                            settingsManager.editBackupReminder { BackupReminderPolicy.recordBackup(it, System.currentTimeMillis(), count) }
                        }
                        AppNoticeBus.info(title = appContext.getString(R.string.pjm_backup_export_success))
                        onExportReady?.invoke(file)
                    },
                    onFailure = { e ->
                        _state.value = FullBackupUiState(errorMessage = e.message ?: appContext.getString(R.string.pjm_backup_verify_failed_bad_pass))
                    },
                )
            }
        }

        fun verifyRestorePassword() {
            val uri = _state.value.pendingUri ?: return
            val pass = _state.value.restorePassword
            if (pass.length < 6) return
            _state.update { it.copy(busy = true, errorMessage = null) }
            val chars = pass.toCharArray()
            viewModelScope.launch {
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val tmp = copyToTemp(uri, "in_")
                            try {
                                BackupRestoreEngine.inspectEncryptedBackup(appContext, tmp, chars)
                            } finally {
                                tmp.delete()
                            }
                        }
                    }
                chars.fill('\u0000')
                result.fold(
                    onSuccess = { manifest ->
                        _state.update {
                            it.copy(mode = FullBackupUiState.Mode.RESTORE_CONFIRM, verifiedCounts = manifest.counts, busy = false, errorMessage = null)
                        }
                    },
                    onFailure = { e ->
                        val msg =
                            if (e is BackupRestoreEngine.InvalidBackupException && e.reason == RestoreFailureReason.BAD_PASSWORD) {
                                appContext.getString(R.string.pjm_backup_verify_failed_bad_pass)
                            } else {
                                appContext.getString(R.string.pjm_backup_verify_failed_invalid, e.message ?: e.javaClass.simpleName)
                            }
                        _state.update { it.copy(mode = FullBackupUiState.Mode.RESTORE_PASSWORD, busy = false, errorMessage = msg) }
                    },
                )
            }
        }

        /** 确认覆盖恢复：报告已由引擎同步落盘，重启后由 RestoreReportHost 展示结果。 */
        fun confirmRestore() {
            val uri = _state.value.pendingUri ?: return
            val chars = _state.value.restorePassword.toCharArray()
            _state.update { it.copy(mode = FullBackupUiState.Mode.WORKING, busy = true, errorMessage = null) }
            viewModelScope.launch {
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val tmp = copyToTemp(uri, "r_")
                            try {
                                val handle = LiveDatabaseHandle(appContext, database)
                                try {
                                    BackupRestoreEngine.restoreEncryptedBackup(
                                        context = appContext,
                                        source = tmp,
                                        password = chars,
                                        closeLiveDatabase = { handle.closeLiveDatabase() },
                                        reopenLiveDatabase = { handle.reopenLiveDatabase() },
                                        databaseFile = appContext.getDatabasePath("pjm_app_database"),
                                    )
                                } finally {
                                    handle.closeTransientHandles()
                                }
                            } finally {
                                tmp.delete()
                            }
                        }
                    }
                chars.fill('\u0000')
                result.fold(
                    onSuccess = {
                        _state.value = FullBackupUiState()
                        AppRestarter.restartAfterRestore(appContext)
                    },
                    onFailure = { e ->
                        _state.value = FullBackupUiState(errorMessage = appContext.getString(R.string.pjm_backup_restore_failed, e.message ?: e.javaClass.simpleName))
                        AppRestarter.restartAfterRestore(appContext)
                    },
                )
            }
        }

        private fun copyToTemp(
            uri: Uri,
            prefix: String,
        ): File {
            val tmp = File(appContext.getDir("s", 0), prefix + (System.nanoTime() % 1_000_000) + ".pjmbak")
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            } ?: throw java.io.IOException("cannot read uri")
            return tmp
        }

        private fun resolveDisplayName(uri: Uri): String =
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: uri.lastPathSegment.orEmpty()
    }
