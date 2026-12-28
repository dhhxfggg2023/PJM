package com.dhhxfggg.pjm

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.PasswordRetryQueue
import com.dhhxfggg.pjm.ui.component.PasswordInputDialog
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 密码错误后重弹密码框的就地提示契约：
 * - 队列记录并更新待办文件的「密码错误」标志，提交重试或清空后不把旧标志泄漏给新请求；
 * - 密码框仅在 [isWrongPassword] 为 true 时于「请输入密码」下方显示红字提示。
 *
 * 遵守 Robolectric 约束：不调用 mainLooper.idle()。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class PasswordWrongRetryUiAndQueueTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun uri(id: String) = Uri.parse("content://wrong-pw/$id")

    private fun str(
        id: Int,
        vararg args: Any,
    ) = composeRule.activity.getString(id, *args)

    @Test
    fun enqueueStoresWrongPasswordFlagAndDefaultsToFalse() {
        val q = PasswordRetryQueue()
        assertTrue(q.enqueue(uri("a"), "a.zip", isWrongPassword = true))
        assertTrue("以密码错误入队的文件 peek 必须带 isWrongPassword=true", q.peek()?.isWrongPassword == true)
        assertFalse("弹框未关闭时第二个文件不抢弹框", q.enqueue(uri("b"), "b.zip"))
        assertEquals(2, q.size)
        assertTrue(q.peek()?.isWrongPassword == true)
    }

    @Test
    fun duplicateUriEnqueueWithWrongPasswordUpdatesExistingEntryOnly() {
        val q = PasswordRetryQueue()
        q.enqueue(uri("a"), "a.zip", isWrongPassword = false)
        q.enqueue(uri("b"), "b.zip", isWrongPassword = false)

        // 队首 a 已占着弹框时，b 的密码错误重试结果回来：只更新 b 的标志，不插队、不重复入队
        assertFalse(q.enqueue(uri("b"), "b.zip", isWrongPassword = true))
        assertEquals(2, q.size)
        assertEquals("a.zip", q.peek()?.fileName)
        assertTrue(q.peek()?.isWrongPassword == false)

        assertEquals("a.zip", q.takeForRetry()?.fileName)
        assertEquals("b.zip", q.peek()?.fileName)
        assertTrue("已在队列中的 URI 再次以 wrong=true 入队必须更新标志", q.peek()?.isWrongPassword == true)

        // 同 URI 再次以默认 false 入队时不能冲掉已知的错误状态
        q.enqueue(uri("b"), "b.zip", isWrongPassword = false)
        assertTrue("已在队列中的条目不应被普通重复入队降级为 false", q.peek()?.isWrongPassword == true)
    }

    @Test
    fun takeForRetryOrClearPreventsStaleWrongFlagLeakingToFreshPrompt() {
        val q = PasswordRetryQueue()
        q.enqueue(uri("a"), "a.zip", isWrongPassword = true)
        assertTrue(q.takeForRetry()?.isWrongPassword == true)

        assertTrue(q.enqueue(uri("a"), "a.zip", isWrongPassword = false))
        assertTrue("takeForRetry 后同 URI 重新首次索要密码不得带旧错误标志", q.peek()?.isWrongPassword == false)

        q.clear()
        assertTrue(q.enqueue(uri("a"), "a.zip", isWrongPassword = true))
        q.clear()
        q.enqueue(uri("a"), "a.zip")
        assertTrue(q.peek()?.isWrongPassword == false)
    }

    @Test
    fun passwordDialogShowsRedRetryHintOnlyWhenWrongPassword() {
        val wrongText = str(R.string.password_wrong_retry)
        val promptText = str(R.string.dialog_msg_password_required, "secret.zip")

        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                PasswordInputDialog(
                    fileName = "secret.zip",
                    onConfirm = {},
                    onDismiss = {},
                    isWrongPassword = true,
                )
            }
        }
        composeRule.onNodeWithText(promptText).assertIsDisplayed()
        composeRule.onNodeWithText(wrongText).assertIsDisplayed()
    }

    @Test
    fun passwordDialogOmitsRetryHintOnFirstPrompt() {
        val wrongText = str(R.string.password_wrong_retry)
        val promptText = str(R.string.dialog_msg_password_required, "secret.zip")

        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                PasswordInputDialog(
                    fileName = "secret.zip",
                    onConfirm = {},
                    onDismiss = {},
                    isWrongPassword = false,
                )
            }
        }
        composeRule.onNodeWithText(promptText).assertIsDisplayed()
        composeRule.onNodeWithText(wrongText).assertDoesNotExist()
    }
}
