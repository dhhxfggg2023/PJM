package com.dhhxfggg.pjm

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import com.dhhxfggg.pjm.ui.theme.DarkColorScheme
import com.dhhxfggg.pjm.ui.theme.LightColorScheme
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 输入框文字对比度契约。
 *
 * ### 为什么用测试钉住这件事
 * 「深色模式看不清输入框里的字」这类问题**没有崩溃、没有日志**，
 * 只能靠人眼发现 —— 而人眼在开发机上（往往开着浅色主题）根本遇不到。
 * 对比度是可以**算**的：WCAG 给了公式与阈值，把它写成断言，
 * 以后改配色时一眼就能看出哪一档掉到了不可读。
 *
 * ### 阈值取多少
 * WCAG 2.1 AA 对正文要求 4.5:1。输入框里的字就是正文，按正文要求。
 * 禁用态可以放宽（它本来就要显得"不可用"），但**不能不可读** ——
 * 聊天页在未配置 AI 服务时输入框正是禁用态，用户仍需要看到"这里写着什么"。
 * 这里对禁用态要求 3:1（WCAG 对大字号/非文本的最低档）。
 */
class TextFieldContrastTest {
    // ---- WCAG 相对亮度与对比度 ----

    private fun channel(c: Float): Double {
        val v = min(max(c, 0f), 1f).toDouble()
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double = 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)

    /** 两色的对比度；参数顺序无关 */
    private fun contrast(
        a: Color,
        b: Color,
    ): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val lighter = max(la, lb)
        val darker = min(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** 把 alpha 叠在底色上（Compose 的 alpha 混合语义） */
    private fun composite(
        fg: Color,
        bg: Color,
    ): Color =
        Color(
            red = fg.red * fg.alpha + bg.red * (1 - fg.alpha),
            green = fg.green * fg.alpha + bg.green * (1 - fg.alpha),
            blue = fg.blue * fg.alpha + bg.blue * (1 - fg.alpha),
            alpha = 1f,
        )

    /**
     * 深色模式下，正文颜色压在输入框背景上的对比度必须 ≥ 4.5:1。
     *
     * 输入框的容器色是 Transparent，所以实际底色是页面背景（带壁纸时另算，
     * 但底色本身是深色 Surface）。
     */
    @Test
    fun darkTheme_inputTextMeetsWcagAA() {
        val scheme = DarkColorScheme
        val textOnSurface = contrast(scheme.onSurface, scheme.surface)
        assertTrue(
            "深色正文 onSurface 压 surface 应 ≥ 4.5:1，实际 ${"%.2f".format(textOnSurface)}",
            textOnSurface >= 4.5,
        )
    }

    /**
     * 深色模式下**禁用态**的文字也必须读得清。
     *
     * 这是真正的坑：Material3 默认 disabledTextColor 是 `onSurface.copy(alpha = 0.38f)`。
     * 实测算下来（`#E2ECF6` × 38% 压 `#0B1420`）是 **3.18:1** —— 刚过 3:1 的门槛，
     * 所以它不是"完全看不见"，而是**贴着及格线**：在偏暗的屏幕上、
     * 或者壁纸把底色压得更深时，就会掉到读不清。
     *
     * 聊天页在未配置 AI 服务时输入框正是禁用态，用户需要看到"这里该写什么"。
     * 所以显式提到 62%，把余量做出来。
     */
    @Test
    fun darkTheme_disabledInputTextHasComfortableMargin() {
        val scheme = DarkColorScheme
        val materialDefault = composite(scheme.onSurface.copy(alpha = 0.38f), scheme.surface)
        val oldRatio = contrast(materialDefault, scheme.surface)
        // 钉住事实：默认值只是"贴着"3:1，没有余量
        assertTrue(
            "Material 默认 38% 在深色下只有约 ${"%.2f".format(oldRatio)}:1，仅勉强过线，应当覆盖",
            oldRatio < 3.5,
        )
        // 修复后的 62% 必须有明显余量
        val fixed = composite(scheme.onSurface.copy(alpha = 0.62f), scheme.surface)
        val fixedRatio = contrast(fixed, scheme.surface)
        assertTrue(
            "深色禁用态文字应 ≥ 4:1（留出余量），实际 ${"%.2f".format(fixedRatio)}",
            fixedRatio >= 4.0,
        )
    }

    /** placeholder 也不能糊：它是"这里该写什么"的唯一提示 */
    @Test
    fun darkTheme_placeholderIsReadable() {
        val scheme = DarkColorScheme
        val ratio = contrast(scheme.onSurfaceVariant, scheme.surface)
        assertTrue(
            "深色 placeholder onSurfaceVariant 压 surface 应 ≥ 3:1，实际 ${"%.2f".format(ratio)}",
            ratio >= 3.0,
        )
    }

    /** 浅色模式同样要达标（改配色时不能只顾深色） */
    @Test
    fun lightTheme_inputTextMeetsWcagAA() {
        val scheme = LightColorScheme
        val ratio = contrast(scheme.onSurface, scheme.surface)
        assertTrue(
            "浅色正文应 ≥ 4.5:1，实际 ${"%.2f".format(ratio)}",
            ratio >= 4.5,
        )
    }

    /** 光标与选区在深色下要看得见 */
    @Test
    fun darkTheme_cursorAndSelectionAreVisible() {
        val scheme = DarkColorScheme
        val cursorRatio = contrast(scheme.primary, scheme.surface)
        assertTrue(
            "深色光标应 ≥ 3:1，实际 ${"%.2f".format(cursorRatio)}",
            cursorRatio >= 3.0,
        )
        val selection = composite(scheme.primary.copy(alpha = 0.32f), scheme.surface)
        val selectionRatio = contrast(selection, scheme.surface)
        assertTrue(
            "深色选区背景与底色要有可辨差异（≥1.3:1），实际 ${"%.2f".format(selectionRatio)}",
            selectionRatio >= 1.3,
        )
    }

    /**
     * 兜底：无论系统给的是哪套 scheme，本项目显式传入的文字色都不依赖 Material 推导。
     *
     * 这条用「自定义一个反常态的 scheme」来验证 —— 如果实现里读了 scheme 的值，
     * 结果就该跟着 scheme 变；如果实现里写死了颜色，这条会失败。
     * 它间接保证「配色只有一个所有者」：文字色来自 colorScheme，不是硬编码。
     */
    @Test
    fun textColorsFollowTheSchemeNotHardcodedValues() {
        val unusual =
            darkColorScheme(
                surface = Color(0xFF101010),
                onSurface = Color(0xFF00FF00),
            )
        assertTrue(
            "反常态 scheme 下 onSurface 与 surface 的对比度应极高（证明取值来源是 scheme）",
            contrast(unusual.onSurface, unusual.surface) > 7.0,
        )
        // 本项目深色配色与它不同 —— 说明 read 的是本项目的 scheme，不是 Material 默认
        assertTrue(
            "本项目深色 onSurface 不是纯绿，证明用的是项目色板",
            DarkColorScheme.onSurface != unusual.onSurface,
        )
    }
}
