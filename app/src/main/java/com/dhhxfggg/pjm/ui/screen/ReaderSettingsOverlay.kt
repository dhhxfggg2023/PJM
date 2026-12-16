package com.dhhxfggg.pjm.ui.screen

import androidx.compose.runtime.Composable
import androidx.core.content.edit

/**
 * 阅读器设置面板（字号/行距/主题/翻页方式等）。
 *
 * 从 ReaderScreen 拆出：只负责渲染与偏好落盘，值的持有仍在 ReaderScreen，
 * 通过回调同步。面板可见性由调用方用系统返回处理器管理。
 */
@Suppress("LongParameterList")
@Composable
internal fun ReaderSettingsOverlay(
    visible: Boolean,
    prefs: android.content.SharedPreferences,
    fontSize: Float,
    lineSpacing: Float,
    paragraphSpacingDp: Int,
    marginDp: Int,
    themeIndex: Int,
    fontFamily: ReaderFontFamily,
    volumeKeyPaging: Boolean,
    keepScreenOn: Boolean,
    brightness: Float,
    indentEm: Int,
    pageTurnMode: PageTurnMode,
    tapTurnMode: TapTurnMode,
    onFontSize: (Float) -> Unit,
    onLineSpacing: (Float) -> Unit,
    onParagraphSpacing: (Int) -> Unit,
    onMargin: (Int) -> Unit,
    onTheme: (Int) -> Unit,
    onFontFamily: (ReaderFontFamily) -> Unit,
    onVolumeKeyPaging: (Boolean) -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    onBrightness: (Float) -> Unit,
    onIndent: (Int) -> Unit,
    onPageTurnMode: (PageTurnMode) -> Unit,
    onTapTurnMode: (TapTurnMode) -> Unit,
    onReset: () -> Unit,
    onBack: () -> Unit,
) {
    if (!visible) return
    ReaderSettingsPage(
        fontSize = fontSize,
        lineSpacing = lineSpacing,
        paragraphSpacingDp = paragraphSpacingDp,
        marginDp = marginDp,
        themeIndex = themeIndex,
        fontFamily = fontFamily,
        volumeKeyPaging = volumeKeyPaging,
        keepScreenOn = keepScreenOn,
        brightness = brightness,
        indentEm = indentEm,
        pageTurnMode = pageTurnMode,
        tapTurnMode = tapTurnMode,
        onFontSize = {
            onFontSize(it)
            prefs.edit { putFloat(PREF_FONT_SIZE, it) }
        },
        onLineSpacing = {
            onLineSpacing(it)
            prefs.edit { putFloat(PREF_LINE_SPACING, it) }
        },
        onParagraphSpacing = {
            onParagraphSpacing(it)
            prefs.edit { putInt(PREF_PARAGRAPH_SPACING, it) }
        },
        onMargin = {
            onMargin(it)
            prefs.edit { putInt(PREF_MARGIN_DP, it) }
        },
        onTheme = {
            onTheme(it)
            prefs.edit {
                putInt(PREF_THEME_INDEX, it)
                if (READER_THEMES[it].isDark) {
                    putInt(PREF_LAST_DARK_THEME, it)
                } else {
                    putInt(PREF_LAST_LIGHT_THEME, it)
                }
            }
        },
        onFontFamily = {
            onFontFamily(it)
            prefs.edit { putString(PREF_FONT_FAMILY, it.name) }
        },
        onVolumeKeyPaging = {
            onVolumeKeyPaging(it)
            prefs.edit { putBoolean(PREF_VOLUME_KEY_PAGING, it) }
        },
        onKeepScreenOn = {
            onKeepScreenOn(it)
            prefs.edit { putBoolean(PREF_KEEP_SCREEN_ON, it) }
        },
        onBrightness = {
            onBrightness(it)
            prefs.edit { putFloat(PREF_BRIGHTNESS, it) }
        },
        onIndent = {
            onIndent(it)
            prefs.edit { putInt(PREF_INDENT, it) }
        },
        onPageTurnMode = {
            onPageTurnMode(it)
            prefs.edit { putString(PREF_PAGE_TURN, it.name) }
        },
        onTapTurnMode = {
            onTapTurnMode(it)
            prefs.edit { putString(PREF_TAP_TURN, it.name) }
        },
        onReset = {
            onReset()
            prefs.edit {
                putFloat(PREF_FONT_SIZE, 18f)
                putFloat(PREF_LINE_SPACING, 1.8f)
                putInt(PREF_PARAGRAPH_SPACING, 8)
                putInt(PREF_MARGIN_DP, 18)
                putInt(PREF_THEME_INDEX, 0)
                putString(PREF_FONT_FAMILY, ReaderFontFamily.Serif.name)
                putInt(PREF_INDENT, 2)
                putString(PREF_PAGE_TURN, PageTurnMode.Horizontal.name)
                putString(PREF_TAP_TURN, TapTurnMode.Sides.name)
                putBoolean(PREF_KEEP_SCREEN_ON, false)
                putFloat(PREF_BRIGHTNESS, -1f)
            }
        },
        onBack = onBack,
    )
}
