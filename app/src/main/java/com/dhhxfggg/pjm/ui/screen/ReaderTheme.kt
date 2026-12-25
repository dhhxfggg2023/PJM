package com.dhhxfggg.pjm.ui.screen

import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import com.dhhxfggg.pjm.R

// 阅读器的配色方案、字体、翻页方式与点击区域模式。

/** 阅读器配色方案 */
internal data class ReaderTheme(
    @androidx.annotation.StringRes val nameRes: Int,
    val background: Long,
    val foreground: Long,
    val isDark: Boolean = false,
)

/** 常用阅读配色：夜间、纸黄、护眼、纯白、深蓝、高对比 */
internal val READER_THEMES =
    listOf(
        ReaderTheme(R.string.reader_theme_night, 0xFF0D0D0F, 0xFFE7E2D6, isDark = true),
        ReaderTheme(R.string.reader_theme_paper, 0xFFF6EFE3, 0xFF3B332A, isDark = false),
        ReaderTheme(R.string.reader_theme_eye, 0xFFCCE8CF, 0xFF20301F, isDark = false),
        ReaderTheme(R.string.reader_theme_white, 0xFFFFFFFF, 0xFF1D1D1F, isDark = false),
        ReaderTheme(R.string.reader_theme_navy, 0xFF14202E, 0xFFC9D6E3, isDark = true),
        ReaderTheme(R.string.reader_theme_contrast, 0xFF000000, 0xFFFFFFFF, isDark = true),
    )

/** 夜间与纸黄在 [READER_THEMES] 中的索引 */
internal const val READER_THEME_NIGHT_INDEX = 0
internal const val READER_THEME_PAPER_INDEX = 1

/**
 * 解析阅读器当前生效主题索引：用户显式选过则尊重；未选过（或恢复默认）时跟随应用明暗，
 * 浅色默认纸黄护眼底、深色默认夜间，不再一律默认黑底。
 */
internal fun resolveReaderThemeIndex(
    savedIndex: Int?,
    appIsDark: Boolean,
): Int = savedIndex?.takeIf { it in READER_THEMES.indices } ?: (if (appIsDark) READER_THEME_NIGHT_INDEX else READER_THEME_PAPER_INDEX)

/**
 * 阅读器顶栏/底栏永远是深色半透明（CHROME_BG），状态栏图标必须用浅色（深色图标会糊进顶栏）；
 * 退出阅读器时恢复应用主题本身的明暗：浅色应用=深色图标，深色应用=浅色图标。
 */
internal fun syncReaderSystemBars(
    context: android.content.Context,
    inReader: Boolean,
    appIsDark: Boolean,
) {
    val activity = context.findReaderActivity() ?: return
    val controller =
        androidx.core.view.WindowCompat
            .getInsetsController(activity.window, activity.window.decorView)
    val lightIcons = if (inReader) false else !appIsDark
    controller.isAppearanceLightStatusBars = lightIcons
    controller.isAppearanceLightNavigationBars = lightIcons
}

private tailrec fun android.content.Context.findReaderActivity(): android.app.Activity? =
    when (this) {
        is android.app.Activity -> this
        is android.content.ContextWrapper -> baseContext.findReaderActivity()
        else -> null
    }

/** 阅读方向：左右翻页 或 上下滚动，二者互斥。 */
internal enum class PageTurnMode(
    @androidx.annotation.StringRes val labelRes: Int,
) {
    /** 左右翻页：整页一次性呈现，页内无纵向滚动 */
    Horizontal(R.string.reader_page_turn_horizontal),

    /** 上下滚动：整本书纵向连续滚动，无左右分页 */
    Vertical(R.string.reader_page_turn_vertical),
    ;

    companion object {
        fun fromName(name: String?): PageTurnMode =
            when (name) {
                "Vertical" -> Vertical
                else -> Horizontal
            }
    }
}

/** 正文字体族：同时映射 Compose 渲染字体与 StaticLayout 测量字体，确保行高/断行完全一致 */
internal enum class ReaderFontFamily(
    @androidx.annotation.StringRes val labelRes: Int,
    val composeFont: FontFamily,
) {
    Serif(R.string.reader_font_serif, FontFamily.Serif),
    Sans(R.string.reader_font_sans, FontFamily.SansSerif),
    Mono(R.string.reader_font_mono, FontFamily.Monospace),
    ;

    fun androidTypeface(): Typeface =
        when (this) {
            Serif -> Typeface.SERIF
            Sans -> Typeface.SANS_SERIF
            Mono -> Typeface.MONOSPACE
        }

    companion object {
        fun fromName(name: String?): ReaderFontFamily = entries.firstOrNull { it.name == name } ?: Serif
    }
}

/** 左右翻页时的点击手势模式 */
internal enum class TapTurnMode(
    @androidx.annotation.StringRes val labelRes: Int,
) {
    /** 两侧翻页：左 30% 上一页，中间 40% 菜单，右 30% 下一页 */
    Sides(R.string.reader_tap_sides),

    /** 单手下翻：左右两侧都翻下一页，中间呼出菜单（左滑仍可回上一页） */
    OneHandNext(R.string.reader_tap_one_hand),

    /** 仅滑动翻页：点击屏幕任意位置只切换菜单显隐，防止误触跳页 */
    SwipeOnly(R.string.reader_tap_swipe_only),
    ;

    companion object {
        fun fromName(name: String?): TapTurnMode = entries.firstOrNull { it.name == name } ?: Sides
    }
}
