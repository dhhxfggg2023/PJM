package com.dhhxfggg.pjm

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.screen.AudioStepperRow
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 音频步进行回归：
 * 旧版本用横向滑条，点一下任意位置就跳到手指处的值，非常容易误触。
 * 改成 −/+ 步进后只有两个明确的命中区能改值，点中间读数不产生任何变化；
 * 到边界时对应按钮禁用，避免「点了没反应」。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class)
class AudioStepperRowUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun str(resId: Int): String = composeRule.activity.getString(resId)

    private fun setUp(
        valueText: String = "0 dB",
        canDecrease: Boolean = true,
        canIncrease: Boolean = true,
        onStep: (Int) -> Unit,
    ) {
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                AudioStepperRow(
                    label = "31 Hz",
                    valueText = valueText,
                    onStep = onStep,
                    canDecrease = canDecrease,
                    canIncrease = canIncrease,
                )
            }
        }
    }

    @Test
    fun minusAndPlusEmitDirectionWithoutTouchingTheValue() {
        val steps = mutableListOf<Int>()
        setUp(onStep = { steps += it })
        composeRule.onNodeWithContentDescription(str(R.string.cd_increase)).performClick()
        composeRule.onNodeWithContentDescription(str(R.string.cd_decrease)).performClick()
        assertEquals(listOf(1, -1), steps)
    }

    @Test
    fun boundaryButtonsAreDisabled() {
        setUp(canDecrease = false, canIncrease = false, onStep = {})
        composeRule.onNodeWithContentDescription(str(R.string.cd_decrease)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(str(R.string.cd_increase)).assertIsNotEnabled()
    }

    @Test
    fun enabledButtonsStayClickable() {
        setUp(onStep = {})
        composeRule.onNodeWithContentDescription(str(R.string.cd_decrease)).assertIsEnabled()
        composeRule.onNodeWithContentDescription(str(R.string.cd_increase)).assertIsEnabled()
    }
}
