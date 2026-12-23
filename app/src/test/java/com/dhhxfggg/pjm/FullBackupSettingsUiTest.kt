package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.screen.FullBackupDialogs
import com.dhhxfggg.pjm.ui.screen.FullBackupUiState
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** O14 全量备份/恢复弹窗的纯 UI 行为契约：口令长度/二次输入一致、凭据默认不带、恢复二次确认。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class FullBackupSettingsUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun str(
        id: Int,
        vararg args: Any,
    ) = composeRule.activity.getString(id, *args)

    @Test
    fun exportConfirmButtonDisabledUntilPasswordValidAndTwiceMatch() {
        var startedPass: String? = null
        var credFlag = true
        var pass by androidx.compose.runtime.mutableStateOf("")
        var confirmPass by androidx.compose.runtime.mutableStateOf("")
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                FullBackupDialogs(
                    state =
                        FullBackupUiState(
                            mode = FullBackupUiState.Mode.EXPORT_PASSWORD,
                            exportPassword = pass,
                            exportConfirmPassword = confirmPass,
                        ),
                    onExportPasswordChange = { pass = it },
                    onExportConfirmPasswordChange = { confirmPass = it },
                    onStartExport = { p, cred ->
                        startedPass = p
                        credFlag = cred
                    },
                    onPickRestoreFile = {},
                    onRestorePasswordChange = {},
                    onVerifyRestorePassword = {},
                    onConfirmRestore = {},
                    onIncludeCredentialsChange = {},
                    onDismiss = {},
                )
            }
        }
        val startLabel = str(R.string.pjm_backup_export_start)
        composeRule.onNodeWithText(startLabel).assertIsNotEnabled()

        composeRule.onNodeWithText(str(R.string.pjm_backup_password_label)).performTextInput("123456")
        composeRule.onNodeWithText(str(R.string.pjm_backup_password_confirm_label)).performTextInput("12345")
        composeRule.onNodeWithText(startLabel).assertIsNotEnabled()

        composeRule.onNodeWithText(str(R.string.pjm_backup_password_confirm_label)).performTextReplacement("123456")
        composeRule.onNodeWithText(startLabel).assertIsEnabled()
        composeRule.onNodeWithText(startLabel).performClick()
        assertEquals("123456", startedPass)
        assertEquals("默认绝不勾选「同时导出 API Key」", false, credFlag)
    }

    @Test
    fun restoreConfirmDialogShowsCountsAndRequiresExplicitConfirm() {
        var confirmed = false
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                FullBackupDialogs(
                    state =
                        FullBackupUiState(
                            mode = FullBackupUiState.Mode.RESTORE_CONFIRM,
                            verifiedCounts = mapOf("memoryHot" to 12, "memoryArchive" to 3, "providers" to 2),
                            pendingUriLabel = "my.pjmbak",
                        ),
                    onExportPasswordChange = {},
                    onExportConfirmPasswordChange = {},
                    onStartExport = { _, _ -> },
                    onPickRestoreFile = {},
                    onRestorePasswordChange = {},
                    onVerifyRestorePassword = {},
                    onConfirmRestore = { confirmed = true },
                    onIncludeCredentialsChange = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.pjm_backup_confirm_restore_title)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.pjm_backup_confirm_restore_message, 12, 3, 2)).assertIsDisplayed()
        assertTrue(!confirmed)
        composeRule.onNodeWithText(str(R.string.pjm_backup_confirm_restore_action)).performClick()
        assertTrue(confirmed)
    }
}
