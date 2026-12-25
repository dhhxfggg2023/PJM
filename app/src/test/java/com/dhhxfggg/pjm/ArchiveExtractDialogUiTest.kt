package com.dhhxfggg.pjm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.screen.viewer.ArchiveExtractPasswordDialog
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 回归守卫（纯状态组合测试，不依赖 Hilt）：
 * 「先关闭外层弹窗、再在页面级宿主里打开密码框」时，密码框必须存活并显示掩码输入。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class ArchiveExtractDialogUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun passwordDialogSurvivesOuterDialogDismissalWhenHostedAtPageLevel() {
        val title = composeRule.activity.getString(R.string.dialog_title_encrypted_archive)
        val confirmLabel = composeRule.activity.getString(R.string.action_confirm)
        val cancelLabel = composeRule.activity.getString(R.string.action_cancel)
        var confirmed: String? = null

        composeRule.setContent {
            PJMTheme(
                settings =
                    com.dhhxfggg.pjm.data.model.Settings
                        .AppSettings(),
            ) {
                var menuOpen by remember { mutableStateOf(true) }
                var dialogOpen by remember { mutableStateOf(false) }
                var password by remember { mutableStateOf("") }
                var wrong by remember { mutableStateOf(false) }

                if (menuOpen) {
                    PjmAeroDialog(
                        onDismissRequest = { menuOpen = false },
                        title = "选择",
                        confirmButton = {
                            PrimaryActionButton(
                                text = "解压",
                                onClick = {
                                    // 与 ArchiveBrowserScreen 完全一致的「页面级宿主」模式：
                                    // 外层关闭只关 menuOpen，不销毁持有 dialogOpen 的父组合。
                                    menuOpen = false
                                    wrong = false
                                    password = ""
                                    dialogOpen = true
                                },
                            )
                        },
                    ) {}
                }

                if (dialogOpen) {
                    ArchiveExtractPasswordDialog(
                        archiveName = "pack.zip",
                        password = password,
                        onPasswordChange = { password = it },
                        wrongPassword = wrong,
                        onConfirm = {
                            confirmed = it
                            dialogOpen = false
                        },
                        onDismiss = { dialogOpen = false },
                    )
                }
            }
        }

        composeRule.onNodeWithText("解压").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(title).assertIsDisplayed()
        // 验证取消按钮为「取消」而非「关闭」
        composeRule.onNodeWithText(cancelLabel).assertIsDisplayed()

        composeRule.onNodeWithText(confirmLabel).assertIsDisplayed().performClick()
        assertEquals("", confirmed)
    }

    @Test
    fun wrongPasswordShowsInlineErrorMessage() {
        val wrongText = composeRule.activity.getString(R.string.error_extract_password_wrong, "secret.7z")
        composeRule.setContent {
            PJMTheme(
                settings =
                    com.dhhxfggg.pjm.data.model.Settings
                        .AppSettings(),
            ) {
                ArchiveExtractPasswordDialog(
                    archiveName = "secret.7z",
                    password = "bad",
                    onPasswordChange = {},
                    wrongPassword = true,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText(wrongText).assertIsDisplayed()
    }
}
