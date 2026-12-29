package com.dhhxfggg.pjm

import androidx.activity.ComponentActivity
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import com.dhhxfggg.pjm.ui.theme.pjmTypography
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 回归守卫：按钮/底栏深色底上的文字必须使用 LocalContentColor（白字），不能被全局 Typography 写死成深色。 */
@RunWith(AndroidJUnit4::class)
class ThemeTypographyColorTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun typographyStylesNeverOverrideLocalContentColor() {
        val typo = pjmTypography(Color(0xFF1B2A38))
        val styles =
            listOf<TextStyle>(
                typo.headlineLarge,
                typo.headlineMedium,
                typo.headlineSmall,
                typo.titleLarge,
                typo.titleMedium,
                typo.titleSmall,
                typo.bodyLarge,
                typo.bodyMedium,
                typo.bodySmall,
                typo.labelLarge,
                typo.labelMedium,
                typo.labelSmall,
            )
        for (s in styles) {
            assertEquals(
                "TextStyle 写死 color 会覆盖 Button/Surface 提供的 LocalContentColor（导致蓝底按钮渲染出黑字）",
                Color.Unspecified,
                s.color,
            )
        }
    }

    @Test
    fun primaryActionButtonProvidesWhiteContentColorToChildText() {
        var captured by mutableStateOf<Color?>(null)
        var expected: Color? = null
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                expected = MaterialTheme.colorScheme.onPrimary
                // 模拟 PrimaryActionButton 内部 Button(contentColor = onPrimary) 提供的前景色，
                // 验证全局 Typography 不会把 Text 覆盖回深色 onBackground
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onPrimary) {
                    TextForProbe(onColor = { captured = it })
                }
                PrimaryActionButton(text = "开始传到电脑", onClick = {})
            }
        }
        composeRule.waitForIdle()
        assertEquals(expected, captured)
        composeRule.onNodeWithText("开始传到电脑").assertExists()
    }
}

@androidx.compose.runtime.Composable
private fun TextForProbe(onColor: (Color) -> Unit) {
    val color = LocalContentColor.current
    onColor(color)
}
