package com.dhhxfggg.pjm

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.dhhxfggg.pjm.domain.backup.BackupReminderPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 按需/增量备份提醒的纯 JVM 单测（覆盖阈值、静默期与开关）。 */
class BackupReminderPolicyTest {
    private val now = 1_800_000_000_000L

    @Test
    fun firstRunWithoutBaselineReminds() {
        assertTrue(BackupReminderPolicy.shouldRemind(now, emptyPreferences(), 0L))
    }

    @Test
    fun recentBackupAndFewNewFilesDoesNotRemind() {
        val prefs =
            prefsOf(
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_FULL_BACKUP_AT_MS, now - 10 * BackupReminderPolicy.DAY_MS),
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_FULL_BACKUP_FILE_COUNT, 1000L),
            )
        assertFalse(BackupReminderPolicy.shouldRemind(now, prefs, 1050L))
    }

    @Test
    fun daysThresholdTriggersReminder() {
        val prefs =
            prefsOf(
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_FULL_BACKUP_AT_MS, now - 31 * BackupReminderPolicy.DAY_MS),
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_FULL_BACKUP_FILE_COUNT, 1000L),
            )
        assertTrue(BackupReminderPolicy.shouldRemind(now, prefs, 1000L))
    }

    @Test
    fun newFilesThresholdTriggersReminder() {
        val prefs =
            prefsOf(
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_FULL_BACKUP_AT_MS, now - 2 * BackupReminderPolicy.DAY_MS),
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_FULL_BACKUP_FILE_COUNT, 1000L),
            )
        assertTrue(BackupReminderPolicy.shouldRemind(now, prefs, 1210L))
    }

    @Test
    fun snoozeSuppressesForSevenDays() {
        val prefs =
            prefsOf(
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_FULL_BACKUP_AT_MS, now - 60 * BackupReminderPolicy.DAY_MS),
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_REMINDER_DISMISSED_AT_MS, now - 3 * BackupReminderPolicy.DAY_MS),
            )
        assertFalse(BackupReminderPolicy.shouldRemind(now, prefs, 5000L))
    }

    @Test
    fun disabledPreferenceSuppressesEvenAfterSnoozeExpires() {
        val prefs =
            prefsOf(
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_FULL_BACKUP_AT_MS, now - 90 * BackupReminderPolicy.DAY_MS),
                kotlin.Pair(BackupReminderPolicy.KEY_LAST_REMINDER_DISMISSED_AT_MS, now - 30 * BackupReminderPolicy.DAY_MS),
                kotlin.Pair(BackupReminderPolicy.KEY_ENABLED, false),
            )
        assertFalse(BackupReminderPolicy.shouldRemind(now, prefs, 0L))
    }

    private fun prefsOf(vararg pairs: Pair<Preferences.Key<*>, Any>): Preferences {
        val out = mutablePreferencesOf()
        for ((key, value) in pairs) {
            @Suppress("UNCHECKED_CAST")
            out[key as Preferences.Key<Any>] = value
        }
        return out
    }
}
