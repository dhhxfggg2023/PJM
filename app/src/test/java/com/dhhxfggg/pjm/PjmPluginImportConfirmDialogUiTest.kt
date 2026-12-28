package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.screen.aiproviders.PjmPluginImportConfirmDialog
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** S22：本地 .pjmplugin 导入确认弹窗——展示包声明与风险提示，确认才导入，取消只关闭。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class PjmPluginImportConfirmDialogUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val manifest =
        PjmPluginManifest(
            id = "demo.plugin",
            name = "演示插件",
            description = "测试包说明",
            version = "1.2",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.example.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )
    private val preview = PjmPluginInstaller.Preview.Ok(manifest = manifest, dexBytes = 1024L)

    private fun str(resId: Int): String = composeRule.activity.getString(resId)

    private fun str(vararg args: Any): String = composeRule.activity.getString(R.string.pjm_plugin_import_confirm_dex, *args)

    @Test
    fun dialogShowsManifestHostsSizeAndWarningBeforeConfirm() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                PjmPluginImportConfirmDialog(preview = preview, existingVersion = null, onDismiss = { dismissed++ }, onConfirm = { confirmed++ })
            }
        }
        composeRule.onNodeWithText(str(R.string.pjm_plugin_import_confirm_title)).assertIsDisplayed()
        composeRule.onNodeWithText(manifest.name + " v" + manifest.version).assertIsDisplayed()
        composeRule.onNodeWithText(manifest.description).assertIsDisplayed()
        composeRule.onNodeWithText("api.example.com", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(str(1, FileUtils.formatFileSize(1024L))).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.pjm_plugin_import_confirm_warning)).assertIsDisplayed()
        assertEquals("弹窗出现时不能已经导入", 0, confirmed)
        composeRule.onNodeWithText(str(R.string.pjm_plugin_import_confirm_action)).performClick()
        assertEquals("点确认才导入", 1, confirmed)
        assertEquals(0, dismissed)
    }

    @Test
    fun cancelDismissesWithoutImporting() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                PjmPluginImportConfirmDialog(preview = preview, existingVersion = null, onDismiss = { dismissed++ }, onConfirm = { confirmed++ })
            }
        }
        composeRule.onNodeWithText(str(R.string.ai_cancel)).performClick()
        assertEquals("取消绝不能触发导入", 0, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun existingPluginShowsUpgradeWarning() {
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                PjmPluginImportConfirmDialog(preview = preview, existingVersion = "0.9", onDismiss = {}, onConfirm = {})
            }
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.pjm_plugin_import_confirm_upgrade, "0.9")).assertIsDisplayed()
    }
}
