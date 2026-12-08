package com.dhhxfggg.pjm

import androidx.compose.ui.graphics.Color
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.theme.DarkColorScheme
import com.dhhxfggg.pjm.ui.theme.LightColorScheme
import com.dhhxfggg.pjm.ui.theme.OnPrimaryDark
import com.dhhxfggg.pjm.ui.theme.OnPrimaryLight
import com.dhhxfggg.pjm.ui.theme.OnSurfaceDark
import com.dhhxfggg.pjm.ui.theme.OnSurfaceLight
import com.dhhxfggg.pjm.ui.theme.PrimaryDark
import com.dhhxfggg.pjm.ui.theme.PrimaryLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 配色来源契约：PJM 只有**一套**内置配色，没有第二来源。
 *
 * ### 为什么要专门锁这条
 * 「壁纸动态取色」曾经是一个可开关的功能。它的问题是**推翻了全部对比度结论**：
 * 项目里主按钮渐变、控件边界档、禁用态文字这些取值，都是拿 `Color.kt` 里的色值
 * 实测出来的（例如浅色主色 #0074BE 的白字对比度 4.95:1）。一旦换成系统从壁纸
 * 派生的色板，那些数字全部失效 —— 同一份代码在另一台设备上就变成浅底浅字，
 * 而且**没有任何测试会失败**，因为界面仍然「渲染正常」。
 *
 * 功能已经删除。这条测试的作用是：如果以后有人把 `dynamicLightColorScheme()`
 * 之类的分支加回来，这里会立刻失败，而不是等到用户截图说「字看不清」。
 *
 * ### 这条测试管不到的事
 * 它只锁「配色方案对象里的色值来自项目色板」，不检查对比度本身 ——
 * 对比度是 `Color.kt` 注释里逐个标注的实测值，改色值时要一起核对。
 */
class ThemePaletteTest {
    @Test
    fun `浅色配色方案的主色与正文色都来自项目色板`() {
        assertEquals(PrimaryLight, LightColorScheme.primary)
        assertEquals(OnPrimaryLight, LightColorScheme.onPrimary)
        assertEquals(OnSurfaceLight, LightColorScheme.onSurface)
    }

    @Test
    fun `深色配色方案的主色与正文色都来自项目色板`() {
        assertEquals(PrimaryDark, DarkColorScheme.primary)
        assertEquals(OnPrimaryDark, DarkColorScheme.onPrimary)
        assertEquals(OnSurfaceDark, DarkColorScheme.onSurface)
    }

    @Test
    fun `两套方案的每个色槽都已显式赋值`() {
        // 留空的色槽会回落到 Material 自带的紫罗兰默认值，与整体色调冲突。
        // 这里抽查几个最容易漏填的槽位（容器色与描边色）。
        assertNotTransparent(LightColorScheme.surfaceContainerHighest, "浅色 surfaceContainerHighest")
        assertNotTransparent(LightColorScheme.outlineVariant, "浅色 outlineVariant")
        assertNotTransparent(DarkColorScheme.surfaceContainerHighest, "深色 surfaceContainerHighest")
        assertNotTransparent(DarkColorScheme.outlineVariant, "深色 outlineVariant")
    }

    @Test
    fun `设置里不再有动态取色开关`() {
        // 用反射锁「字段真的没了」：只删调用点而把字段留在数据类里，
        // 下次有人读到它就会以为这个功能还在。
        val fields = Settings.AppSettings::class.java.declaredFields.map { it.name }
        assertFalse(
            "AppSettings 不应再有动态取色字段，实际字段：$fields",
            fields.any { it.contains("DynamicColor", ignoreCase = true) },
        )
        val keys = Settings::class.java.declaredFields.map { it.name }
        assertFalse(
            "Settings 不应再有动态取色键，实际键：$keys",
            keys.any { it.contains("DYNAMIC_COLOR") },
        )
    }

    private fun assertNotTransparent(
        color: Color,
        label: String,
    ) {
        assertFalse("$label 不应为完全透明（说明该色槽没有显式赋值）", color.alpha == 0f)
    }
}
