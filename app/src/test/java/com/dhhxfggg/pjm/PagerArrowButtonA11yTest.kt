package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.component.PagerArrowButton
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** PagerArrowButton 无障碍标签与触控尺寸契约 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class PagerArrowButtonA11yTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun str(id: Int) = composeRule.activity.getString(id)

    @Test
    fun defaultContentDescriptionsMatchDirection() {
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                PagerArrowButton(forward = false, enabled = true, onClick = {})
                PagerArrowButton(forward = true, enabled = true, onClick = {})
            }
        }
        composeRule.onNodeWithContentDescription(str(R.string.pager_arrow_previous)).assertExists()
        composeRule.onNodeWithContentDescription(str(R.string.pager_arrow_next)).assertExists()
        composeRule
            .onNodeWithContentDescription(str(R.string.pager_arrow_previous))
            .fetchSemanticsNode()
            .config
            .let { cfg -> assertFalse("上一项按钮合并语义里不应残留 ‹ 字符 Text 属性", cfg.contains(SemanticsProperties.Text)) }
        composeRule
            .onNodeWithContentDescription(str(R.string.pager_arrow_next))
            .fetchSemanticsNode()
            .config
            .let { cfg -> assertFalse("下一项按钮合并语义里不应残留 › 字符 Text 属性", cfg.contains(SemanticsProperties.Text)) }
    }

    @Test
    fun minimumTouchSizeAndClickStillWork() {
        var clicks = 0
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                PagerArrowButton(forward = true, enabled = true, onClick = { clicks++ }, modifier = Modifier.size(16.dp))
            }
        }
        composeRule
            .onNodeWithContentDescription(str(R.string.pager_arrow_next))
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, clicks)
    }

    @Test
    fun customContentDescriptionOverridesDefault() {
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                PagerArrowButton(
                    forward = false,
                    enabled = true,
                    onClick = {},
                    contentDescription = "上一页",
                )
            }
        }
        composeRule.onNodeWithContentDescription("上一页").assertExists()
        composeRule.onNodeWithContentDescription(str(R.string.pager_arrow_previous)).assertDoesNotExist()
    }
}
