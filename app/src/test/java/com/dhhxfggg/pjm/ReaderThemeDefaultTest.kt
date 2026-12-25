package com.dhhxfggg.pjm

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.screen.READER_THEMES
import com.dhhxfggg.pjm.ui.screen.READER_THEME_NIGHT_INDEX
import com.dhhxfggg.pjm.ui.screen.READER_THEME_PAPER_INDEX
import com.dhhxfggg.pjm.ui.screen.resolveReaderThemeIndex
import com.dhhxfggg.pjm.ui.theme.DarkColorScheme
import com.dhhxfggg.pjm.ui.theme.LocalAppDarkTheme
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 文本预览/阅读器默认背景与对比度回归测试。
 *
 * 缺陷背景：PREF_THEME_INDEX 默认 0 恰好是「夜间」黑底，导致所有未手动选过阅读主题的
 * 文本预览（压缩包内 txt、库内 txt、聊天附件文本）一律黑底；且黑底下状态栏图标与底栏
 * 禁用态「上一章/下一章」仍是浅色主题的深色字，几乎看不见。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class ReaderThemeDefaultTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun unsavedThemeFollowsAppDarkness() {
        assertEquals(READER_THEME_PAPER_INDEX, resolveReaderThemeIndex(null, appIsDark = false))
        assertEquals(READER_THEME_NIGHT_INDEX, resolveReaderThemeIndex(null, appIsDark = true))
        assertEquals(READER_THEME_PAPER_INDEX, resolveReaderThemeIndex(-1, appIsDark = false))
    }

    @Test
    fun explicitUserChoiceIsAlwaysRespected() {
        assertEquals(READER_THEME_NIGHT_INDEX, resolveReaderThemeIndex(READER_THEME_NIGHT_INDEX, appIsDark = false))
        assertEquals(READER_THEME_PAPER_INDEX, resolveReaderThemeIndex(READER_THEME_PAPER_INDEX, appIsDark = true))
        assertEquals(4, resolveReaderThemeIndex(4, appIsDark = false))
    }

    @Test
    fun defaultThemeIsLightReadableInLightAppTheme() {
        val theme = READER_THEMES[resolveReaderThemeIndex(null, appIsDark = false)]
        assertFalse("浅色应用主题下默认阅读背景不得是黑底", theme.isDark)
        assertEquals(0xFFF6EFE3L, theme.background)
    }

    @Test
    fun appDarkThemeLocalSurvivesChatAttachmentDarkMaterialThemeOverride() {
        var observedByReader = true
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings(theme = "light")) {
                // 聊天附件预览会局部覆盖 MaterialTheme 为 DarkColorScheme，
                // 阅读器默认主题必须跟随应用明暗（LocalAppDarkTheme），不能被局部 MaterialTheme 带黑。
                MaterialTheme(colorScheme = DarkColorScheme) {
                    observedByReader = LocalAppDarkTheme.current
                    ShowThemeLabel()
                }
            }
        }
        composeRule.onNodeWithText("reader-theme-label").assertExists()
        assertFalse("浅色应用主题下即便外层 MaterialTheme 被覆盖为深色，阅读器也不应默认黑底", observedByReader)
    }

    @Composable
    private fun ShowThemeLabel() {
        androidx.compose.material3.Text("reader-theme-label")
    }
}
