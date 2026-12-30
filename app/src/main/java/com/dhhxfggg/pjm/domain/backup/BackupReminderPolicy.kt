package com.dhhxfggg.pjm.domain.backup

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey

/**
 * 按需 / 增量备份提醒的纯逻辑与持久化键。
 *
 * 只做本地计算、**不发系统通知**：PJM 的约定是把状态呈现在应用内提示条上，
 * 由用户决定「立即备份 / 稍后 / 不再提醒」。状态键写在 `app_settings` DataStore，
 * 该 DataStore 已在 [BackupSnapshotFormat.ALLOWED_DATASTORES] 白名单内，
 * 因此提醒开关与基线会随 `.pjmbak` 一起恢复，无需改备份格式。
 */
object BackupReminderPolicy {
    val KEY_LAST_FULL_BACKUP_AT_MS = longPreferencesKey("last_full_backup_at_ms")
    val KEY_LAST_FULL_BACKUP_FILE_COUNT = longPreferencesKey("last_full_backup_file_count")
    val KEY_LAST_USB_SYNC_AT_MS = longPreferencesKey("last_usb_sync_at_ms")
    val KEY_LAST_REMINDER_DISMISSED_AT_MS = longPreferencesKey("last_backup_reminder_dismissed_at_ms")
    val KEY_ENABLED = booleanPreferencesKey("backup_reminder_enabled")

    const val DEFAULT_DAYS = 30L
    const val DEFAULT_NEW_FILES = 200L
    const val SNOOZE_DAYS = 7L
    const val DAY_MS = 24L * 60 * 60 * 1000

    /**
     * 判断是否需要提醒。
     *
     * @param now 当前时间（毫秒）
     * @param prefs `app_settings` 当前偏好
     * @param currentFileCount 当前活跃文件数（`WHERE deletedAt IS NULL`）
     */
    fun shouldRemind(
        now: Long,
        prefs: Preferences,
        currentFileCount: Long,
        daysThreshold: Long = DEFAULT_DAYS,
        newFilesThreshold: Long = DEFAULT_NEW_FILES,
    ): Boolean {
        if (prefs[KEY_ENABLED] == false) return false
        val dismissedAt = prefs[KEY_LAST_REMINDER_DISMISSED_AT_MS] ?: 0L
        if (now - dismissedAt < SNOOZE_DAYS * DAY_MS) return false
        val lastBackupAt = prefs[KEY_LAST_FULL_BACKUP_AT_MS] ?: return true
        val lastFileCount = prefs[KEY_LAST_FULL_BACKUP_FILE_COUNT] ?: 0L
        val daysElapsed = (now - lastBackupAt) / DAY_MS
        val newFiles = (currentFileCount - lastFileCount).coerceAtLeast(0L)
        return daysElapsed >= daysThreshold || newFiles >= newFilesThreshold
    }

    /** 备份成功时记录基线；重置「不再提醒」与稍后提醒计时。 */
    fun recordBackup(
        editor: MutablePreferences,
        now: Long,
        fileCount: Long,
    ) {
        editor[KEY_LAST_FULL_BACKUP_AT_MS] = now
        editor[KEY_LAST_FULL_BACKUP_FILE_COUNT] = fileCount
        editor[KEY_LAST_REMINDER_DISMISSED_AT_MS] = 0L
        editor[KEY_ENABLED] = true
    }
}
