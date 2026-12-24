package com.dhhxfggg.pjm

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.ui.component.PjmFolderPickerDialog
import com.dhhxfggg.pjm.ui.screen.SettingsPage
import com.dhhxfggg.pjm.ui.screen.TakeoverPermissionSection
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 按需权限 UI 交互测试：验证「无权限不假确认」「接管页不自动弹权限」「点击才申请」。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class PermissionOnDemandUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun str(resId: Int): String = composeRule.activity.getString(resId)

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun folderPickerNeverConfirmsUngrantedFilePathWhenNoPermission() {
        var selected: String? = null
        var safRequested = false
        var allFilesRequested = false
        composeRule.setContent {
            PJMTheme(
                settings =
                    com.dhhxfggg.pjm.data.model.Settings
                        .AppSettings(),
            ) {
                PjmFolderPickerDialog(
                    onDismiss = {},
                    onFolderSelected = { selected = it.toString() },
                    onRequestSafAuth = { safRequested = true },
                    onRequestAllFilesAccess = { allFilesRequested = true },
                )
            }
        }
        composeRule.waitForIdle()
        // 未授权时按钮文案变为「需授权后选择」，点击后必须走授权而不是回调不可读路径
        composeRule.onNodeWithText(str(R.string.filebrowser_confirm_need_auth)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertNull("未授权目录绝不可返回 file:// 路径给扫描器", selected)
        assertTrue("未授权点击确认应发起授权流程", safRequested || allFilesRequested)
    }

    @Test
    fun fileAccessPermissionsPageRendersWithoutAutoRequestingPermissions() {
        val shadowApp = shadowOf(app)
        shadowApp.clearNextStartedActivities()
        composeRule.setContent {
            PJMTheme(
                settings =
                    com.dhhxfggg.pjm.data.model.Settings
                        .AppSettings(),
            ) {
                com.dhhxfggg.pjm.ui.screen
                    .FileAccessPermissionsPage()
            }
        }
        Thread.sleep(500)
        composeRule.waitForIdle()
        assertNull("文件与系统权限页进入时不得自动跳转设置页", shadowApp.peekNextStartedActivity())
        composeRule.onNodeWithText(str(R.string.file_perm_media_title)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.file_perm_all_files_title)).assertIsDisplayed()
    }

    @Test
    fun takeoverPermissionCardDoesNotAutoLaunchAnyActivityOrDialogOnCompose() {
        val shadowApp = shadowOf(app)
        shadowApp.clearNextStartedActivities()
        composeRule.setContent {
            PJMTheme(
                settings =
                    com.dhhxfggg.pjm.data.model.Settings
                        .AppSettings(),
            ) { TakeoverPermissionSection(enabled = false) }
        }
        // 给重组与 LaunchedEffect 留出执行时间
        Thread.sleep(800)
        composeRule.waitForIdle()
        assertNull("进入接管权限卡绝不能自动跳系统设置或权限页", shadowApp.peekNextStartedActivity())
        assertNull("进入接管权限卡绝不能自动发系统广播/Intent", shadowApp.nextStartedActivityForResult)

        // 主动点击「所有文件访问」入口才跳系统设置页
        composeRule.onNodeWithText(str(R.string.takeover_perm_all_files_title)).assertIsDisplayed().performClick()
        val started: Intent? = shadowApp.peekNextStartedActivity()
        assertNotNull("用户点击后必须打开系统所有文件访问设置页", started)
    }

    @Test
    fun fileAccessPermissionsSettingsLeafPageIsTopLevelAndHasCorrectDepth() {
        assertEquals(SettingsPage.FileAccessPermissions, SettingsPage.entries.first { it.name == "FileAccessPermissions" })
        assertEquals(
            1,
            com.dhhxfggg.pjm.ui.screen
                .settingsPageDepth(SettingsPage.FileAccessPermissions),
        )
        assertNull(
            com.dhhxfggg.pjm.ui.screen
                .settingsPageParent(SettingsPage.FileAccessPermissions),
        )
    }
}
