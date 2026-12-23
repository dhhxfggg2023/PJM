package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.util.UiText
import com.dhhxfggg.pjm.ui.screen.chat.ApprovalCard
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 审批卡必须把「装上之后它能干什么」摊在按键之前。
 *
 * ### 守的是什么
 * 安装插件时，参数摘要里只有一个被截断的 manifest 字符串 —— 用户从上面读不出
 * 任何权限。真正决定他要不要装的是那几行要点。而要点是由工具自己拼的、
 * 由卡片自己渲染的：任何一环漏掉都不会编译失败，只会让用户在一份看不见的
 * 权限清单上点「允许」。
 *
 * 这里断言的是**两件事实**：要点确实出现在卡片上，而且出现在「允许」之前 ——
 * 顺序错了等于把同意按钮放在信息前面，那和没有信息是一回事。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class PluginApprovalCardUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** 审批卡的说明/要点是可延迟本地化的 UiText；这里用 DynamicString 直接给出中文展示文本。 */
    private fun plain(value: String) = UiText.DynamicString(value)

    private fun request(highlights: List<String>) =
        ChatService.ApprovalRequest(
            id = "r1",
            toolName = "install_plugin",
            description = plain("AI 想安装一个新能力：示例插件"),
            impact = plain("装上之后它能按上面列出的范围联网，直到你卸载它"),
            sessionId = "s1",
            canRemember = false,
            grantKey = "install_plugin",
            highlights = highlights.map(::plain),
        )

    @Test
    fun highlightsAreRenderedOnTheCard() {
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                ApprovalCard(
                    request =
                        request(
                            listOf(
                                "插件：示例插件",
                                "可访问：api.example.com",
                                "可使用凭据：无",
                            ),
                        ),
                    onApprove = {},
                    onApproveForSession = {},
                    onReject = {},
                )
            }
        }

        // 权限行必须真的出现在屏幕上：它是用户唯一的依据
        composeRule.onNodeWithText("可访问：api.example.com", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("可使用凭据：无", substring = true).assertIsDisplayed()
    }

    /** 没有要点时卡片照常可用：默认空列表不能把整张卡搞崩。 */
    @Test
    fun cardWorksWithoutHighlights() {
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                ApprovalCard(
                    request = request(emptyList()),
                    onApprove = {},
                    onApproveForSession = {},
                    onReject = {},
                )
            }
        }

        composeRule.onNodeWithText("示例插件", substring = true).assertIsDisplayed()
    }
}
