package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.screen.ClearLogsConfirmDialog
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 「清除日志」确认弹窗的界面回归测试。
 *
 * 旧行为：点「清除日志」立刻删除，没有确认。日志里是当次问题的现场，误触无法撤销。
 * 现在必须先经过确认弹窗：说明后果、给出取消与「清除」两个出口。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class ClearLogsConfirmDialogUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val testSettings = Settings.AppSettings()

    private fun str(resId: Int): String = composeRule.activity.getString(resId)

    @Test
    fun dialogExplainsConsequenceAndRequiresExplicitConfirm() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                ClearLogsConfirmDialog(visible = true, onDismiss = { dismissed++ }, onConfirm = { confirmed++ })
            }
        }
        composeRule.onNodeWithText(str(R.string.dialog_title_clear_logs_confirm)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.dialog_msg_clear_logs_confirm)).assertIsDisplayed()
        assertEquals("弹窗刚出现时不能已经算确认", 0, confirmed)

        composeRule.onNodeWithText(str(R.string.action_clear_logs_confirm)).performClick()
        assertEquals("点「清除」才回调 onConfirm", 1, confirmed)
        assertEquals(0, dismissed)
    }

    @Test
    fun cancelDismissesWithoutConfirming() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                ClearLogsConfirmDialog(visible = true, onDismiss = { dismissed++ }, onConfirm = { confirmed++ })
            }
        }
        composeRule.onNodeWithText(str(R.string.action_cancel)).performClick()
        assertEquals("取消绝不能触发清除", 0, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun invisibleDialogRendersNothing() {
        var confirmed = 0
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                ClearLogsConfirmDialog(visible = false, onDismiss = {}, onConfirm = { confirmed++ })
            }
        }
        assertEquals(0, confirmed)
    }
}
