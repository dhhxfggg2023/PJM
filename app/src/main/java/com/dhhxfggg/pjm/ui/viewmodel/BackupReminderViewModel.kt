package com.dhhxfggg.pjm.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.db.AgentDao
import com.dhhxfggg.pjm.domain.backup.BackupReminderPolicy
import com.dhhxfggg.pjm.domain.util.SettingsManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 首页增量备份提醒条：只做本地计算，不发系统通知。 */
@HiltViewModel
class BackupReminderViewModel
    @Inject
    constructor(
        private val settingsManager: SettingsManager,
        private val agentDao: AgentDao,
    ) : ViewModel() {
        private val _showReminder = MutableStateFlow(false)
        val showReminder = _showReminder.asStateFlow()

        fun refresh(now: Long = System.currentTimeMillis()) {
            viewModelScope.launch(Dispatchers.IO) {
                val prefs = settingsManager.backupReminderPreferences()
                val count = agentDao.activeFileCount()
                _showReminder.value = BackupReminderPolicy.shouldRemind(now, prefs, count)
            }
        }

        fun snooze(now: Long = System.currentTimeMillis()) {
            viewModelScope.launch(Dispatchers.IO) {
                settingsManager.editBackupReminder {
                    it[BackupReminderPolicy.KEY_LAST_REMINDER_DISMISSED_AT_MS] = now
                }
                _showReminder.value = false
            }
        }

        fun disable() {
            viewModelScope.launch(Dispatchers.IO) {
                settingsManager.editBackupReminder { it[BackupReminderPolicy.KEY_ENABLED] = false }
                _showReminder.value = false
            }
        }

        suspend fun recordBackupNow(
            fileCount: Long,
            now: Long = System.currentTimeMillis(),
        ) = withContext(Dispatchers.IO) {
            settingsManager.editBackupReminder { BackupReminderPolicy.recordBackup(it, now, fileCount) }
            _showReminder.value = false
        }
    }
