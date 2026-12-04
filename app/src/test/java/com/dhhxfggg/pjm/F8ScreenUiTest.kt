package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.component.PjmDeleteConfirmDialog
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.theme.LucideIconPack
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 界面层的 Compose 测试（#261）。
 *
 * 此前项目里的测试只覆盖纯函数与工具类，**一个可组合界面都没测过**。
 * 于是这类只有「点下去才知道」的问题长期没人守：
 *  - 删除确认弹窗一打开就默认全选（#179）—— 用户只看一眼标题就点确认，整批文件没了；
 *  - 不可逆操作缺二次确认；
 *  - 空状态没有出口动作，用户只能干瞪眼。
 *
 * 这些都是**语义**问题而不是样式问题，恰恰最该有测试：
 * 断言的是「默认不勾选」「没勾选时确认按钮禁用」「勾选后才可确认」。
 *
 * ### 两条踩过的坑
 * 1. **不能**用应用真实的 `MainApplication`：它的 `onCreate` 会做磁盘 IO 与后台协程，
 *    在 Robolectric 的 Compose UI 测试里会把测试线程挂死。测试用普通 `Application`。
 * 2. **文案不能写死**：Robolectric 按设备 locale 取 `values`/`values-en`，
 *    写死中文会在英文 locale 下全部落空。这里一律从 `R.string` 取当前 locale 的文案。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class F8ScreenUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** 主题需要一份设置快照；默认值即「首次安装时的行为」，测试里不必逐项指定 */
    private val testSettings = Settings.AppSettings()

    /** 取当前 locale 下的文案，避免写死中英文 */
    private fun str(resId: Int): String = composeRule.activity.getString(resId)

    private fun entity(
        path: String,
        name: String,
        size: Long = 1024L,
    ) = FileEntity(
        relativePath = path,
        name = name,
        size = size,
        category = "others",
        lastModified = 1_700_000_000_000L,
        isImage = false,
        extension = "txt",
        contentHash = null,
        importedAt = 1_700_000_000_000L,
    )

    /**
     * 删除确认弹窗**默认不勾选任何一项**（#179）。
     *
     * 旧实现默认全选，弹窗一打开就是「全删」：
     * 用户只看一眼标题就点确认，整批文件就没了。
     */
    @Test
    fun deleteDialogStartsWithNothingSelected() {
        val candidates = listOf(entity("others/a.txt", "a.txt"), entity("others/b.txt", "b.txt"))
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                PjmDeleteConfirmDialog(
                    title = str(R.string.action_delete),
                    candidates = candidates,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }
        // 确认按钮文案带选中数量：初始必须是 0，且按钮禁用
        val confirmLabel = str(R.string.action_delete_selected).format(0)
        composeRule.onNodeWithText(confirmLabel).assertIsDisplayed().assertIsNotEnabled()
    }

    /**
     * 勾选后确认按钮才可用 —— 不可逆操作的闸门。
     */
    @Test
    fun deleteDialogEnablesConfirmOnlyAfterSelection() {
        val candidates = listOf(entity("others/a.txt", "a.txt"))
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                PjmDeleteConfirmDialog(
                    title = str(R.string.action_delete),
                    candidates = candidates,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.action_delete_selected).format(0)).assertIsNotEnabled()
        // 点「全选」后应变为 1 并可点
        composeRule.onNodeWithText(str(R.string.action_select_all)).performClick()
        composeRule
            .onNodeWithText(str(R.string.action_delete_selected).format(1))
            .assertIsDisplayed()
            .assertIsEnabled()
    }

    /**
     * 确认回调必须只带上**用户勾选的**文件。
     */
    @Test
    fun deleteDialogConfirmsOnlyCheckedFiles() {
        val candidates = listOf(entity("others/a.txt", "a.txt"), entity("others/b.txt", "b.txt"))
        var confirmed: List<FileEntity> = emptyList()
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                PjmDeleteConfirmDialog(
                    title = str(R.string.action_delete),
                    candidates = candidates,
                    onDismiss = {},
                    onConfirm = { confirmed = it },
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.action_select_all)).performClick()
        composeRule.onNodeWithText(str(R.string.action_delete_selected).format(2)).performClick()
        assertEquals("确认时必须带上全部勾选项", 2, confirmed.size)
    }

    /**
     * 取消回调必须触发 —— 用户要能反悔。
     */
    @Test
    fun deleteDialogDismissIsInvokable() {
        val candidates = listOf(entity("others/a.txt", "a.txt"))
        var dismissed = false
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                PjmDeleteConfirmDialog(
                    title = str(R.string.action_delete),
                    candidates = candidates,
                    onDismiss = { dismissed = true },
                    onConfirm = {},
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.action_cancel)).performClick()
        assertTrue("取消按钮必须能反悔", dismissed)
    }

    /**
     * 空状态必须给出可执行的出口动作，而不只是「这里是空的」。
     */
    @Test
    fun emptyStateExposesItsAction() {
        var acted = false
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                PjmEmptyState(
                    icon = LucideIconPack.stateEmpty,
                    title = str(R.string.discovery_empty_title),
                    description = str(R.string.discovery_empty_hint),
                    actionLabel = str(R.string.action_store_and_classify),
                    onAction = { acted = true },
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.discovery_empty_title)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.action_store_and_classify)).performClick()
        assertTrue("空状态的出口动作必须可点", acted)
    }

    /**
     * 冒烟：普通文本组合能正常渲染（守住 setContent + 主题这条基础链路）。
     */
    @Test
    fun plainTextComposes() {
        composeRule.setContent {
            PJMTheme(settings = testSettings) {
                Text("PJM")
            }
        }
        composeRule.onNodeWithText("PJM").assertIsDisplayed()
    }
}
