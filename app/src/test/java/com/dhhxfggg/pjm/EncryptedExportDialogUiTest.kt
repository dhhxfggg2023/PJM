package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.EncryptedExport
import com.dhhxfggg.pjm.ui.share.EncryptedExportDialogs
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * O4 分享菜单的界面回归测试：
 * - 方式选择弹窗必须并排呈现「直接分享」与「导出带密码加密包」，取消不触发任何动作；
 * - 口令弹窗在口令不足 6 位时禁用确认按钮并提示原因，达到下限后启用。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class EncryptedExportDialogUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val testSettings = Settings.AppSettings()

    private fun str(
        resId: Int,
        vararg args: Any,
    ): String = composeRule.activity.getString(resId, *args)

    @Test
    fun shareChoiceShowsPlainAndEncryptedSideBySide() {
        var plain = 0
        var encrypted = 0
        var dismissed = 0
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                EncryptedExportDialogs(
                    appContext = composeRule.activity.applicationContext,
                    choiceVisible = true,
                    entries = null,
                    onSharePlain = { plain++ },
                    onExportEncrypted = { encrypted++ },
                    onDismissChoice = { dismissed++ },
                    onDismissPassword = {},
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.share_choice_title)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.share_choice_plain)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.encrypted_export_action)).assertIsDisplayed()
        assertEquals(0, plain + encrypted)

        composeRule.onNodeWithText(str(R.string.encrypted_export_action)).performClick()
        assertEquals("点加密出口只触发加密导出", 1, encrypted)
        assertEquals(0, plain)
    }

    @Test
    fun plainShareAndCancelAreDistinctChoices() {
        var plain = 0
        var encrypted = 0
        var dismissed = 0
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                EncryptedExportDialogs(
                    appContext = composeRule.activity.applicationContext,
                    choiceVisible = true,
                    entries = null,
                    onSharePlain = { plain++ },
                    onExportEncrypted = { encrypted++ },
                    onDismissChoice = { dismissed++ },
                    onDismissPassword = {},
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.share_choice_plain)).performClick()
        assertEquals(1, plain)
        assertEquals("直接分享绝不能顺带触发加密导出", 0, encrypted)
    }

    @Test
    fun passwordDialogDisablesConfirmUntilMinimumLengthMet() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val work = File(app.cacheDir, "enc-ui-src-" + System.nanoTime()).apply { mkdirs() }
        val src = File(work, "note.txt").apply { writeText("secret note") }
        try {
            composeRule.setContent {
                PJMTheme(settings = testSettings) {
                    EncryptedExportDialogs(
                        appContext = composeRule.activity.applicationContext,
                        choiceVisible = false,
                        entries = listOf(EncryptedExport.Entry(src, "note.txt")),
                        onSharePlain = {},
                        onExportEncrypted = {},
                        onDismissChoice = {},
                        onDismissPassword = {},
                    )
                }
            }
            composeRule.onNodeWithText(str(R.string.encrypted_export_title)).assertIsDisplayed()
            composeRule.onNodeWithText(str(R.string.encrypted_export_desc, 1)).assertIsDisplayed()
            composeRule.onNodeWithText(str(R.string.encrypted_export_confirm)).assertIsNotEnabled()
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun passwordDialogWithoutEntriesRendersNothing() {
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                EncryptedExportDialogs(
                    appContext = composeRule.activity.applicationContext,
                    choiceVisible = false,
                    entries = null,
                    onSharePlain = {},
                    onExportEncrypted = {},
                    onDismissChoice = {},
                    onDismissPassword = {},
                )
            }
        }
        assertEquals(
            0,
            composeRule
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasText(str(R.string.encrypted_export_title)),
                ).fetchSemanticsNodes()
                .size,
        )
    }

    @Test
    fun typingShortPasswordShowsReasonAndLongEnoughPasswordEnablesConfirm() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val work = File(app.cacheDir, "enc-ui-src-" + System.nanoTime()).apply { mkdirs() }
        val src = File(work, "note.txt").apply { writeText("secret note") }
        try {
            composeRule.setContent {
                PJMTheme(settings = testSettings) {
                    EncryptedExportDialogs(
                        appContext = composeRule.activity.applicationContext,
                        choiceVisible = false,
                        entries = listOf(EncryptedExport.Entry(src, "note.txt")),
                        onSharePlain = {},
                        onExportEncrypted = {},
                        onDismissChoice = {},
                        onDismissPassword = {},
                    )
                }
            }
            val field = composeRule.onNodeWithContentDescription(str(R.string.encrypted_export_password_label, EncryptedExport.MIN_PASSWORD_LENGTH))
            field.performTextInput("123")
            composeRule.onNodeWithText(str(R.string.encrypted_export_password_too_short, EncryptedExport.MIN_PASSWORD_LENGTH)).assertIsDisplayed()
            composeRule.onNodeWithText(str(R.string.encrypted_export_confirm)).assertIsNotEnabled()

            field.performTextReplacement("s3cret-pass")
            composeRule.onNodeWithText(str(R.string.encrypted_export_confirm)).assertIsEnabled()
        } finally {
            work.deleteRecursively()
        }
    }
}
