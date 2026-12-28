package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.transfer.PcFolder
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.screen.TransferPullConfirmDialog
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 取回前确认弹窗的界面回归：必须展示选中规模，确认才回调 onConfirm，取消只关闭。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class TransferPullConfirmDialogUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val folders =
        listOf(
            PcFolder(category = "images", date = "2026-01-01", count = 3, size = 1000L),
            PcFolder(category = "videos", date = "2026-01-01", count = 1, size = 2048L),
        )
    private val selected = setOf(folders[0].key, folders[1].key)

    private fun str(resId: Int): String = composeRule.activity.getString(resId)

    private fun str(vararg args: Any): String = composeRule.activity.getString(R.string.transfer_pull_confirm_msg, *args)

    @Test
    fun dialogShowsSummaryAndRequiresExplicitConfirm() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                TransferPullConfirmDialog(folders = folders, selectedKeys = selected, onDismiss = { dismissed++ }, onConfirm = { confirmed++ })
            }
        }
        composeRule.onNodeWithText(str(R.string.transfer_pull_confirm_title)).assertIsDisplayed()
        composeRule.onNodeWithText(str(2, 4, FileUtils.formatFileSize(3048L))).assertIsDisplayed()
        assertEquals("弹窗出现时不能已经算确认", 0, confirmed)
        composeRule.onNodeWithText(str(R.string.transfer_pull_confirm_action)).performClick()
        assertEquals("点确认才回调 onConfirm", 1, confirmed)
        assertEquals(0, dismissed)
    }

    @Test
    fun cancelDismissesWithoutConfirming() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                TransferPullConfirmDialog(folders = folders, selectedKeys = selected, onDismiss = { dismissed++ }, onConfirm = { confirmed++ })
            }
        }
        composeRule.onNodeWithText(str(R.string.action_cancel)).performClick()
        assertEquals("取消绝不能触发导入", 0, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun noSelectionRendersNothing() {
        var confirmed = 0
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                TransferPullConfirmDialog(folders = folders, selectedKeys = emptySet(), onDismiss = {}, onConfirm = { confirmed++ })
            }
        }
        composeRule.onAllNodesWithText(str(R.string.transfer_pull_confirm_title)).assertCountEquals(0)
        assertEquals(0, confirmed)
    }
}
