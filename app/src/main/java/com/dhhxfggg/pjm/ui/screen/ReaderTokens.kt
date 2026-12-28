package com.dhhxfggg.pjm.ui.screen

import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.reader.BookLoadFailure

/** 阅读器全局常量与纯映射：从 ReaderScreen 拆出，供分页效果与设置面板共用。 */
internal const val POSITION_SAVE_DEBOUNCE_MS = 400L
internal const val LAYOUT_DEBOUNCE_MS = 150L
internal const val INITIAL_CHROME_HIDE_DELAY_MS = 2200L
internal val READER_TOP_BAR_HEIGHT = 52.dp
internal val READER_FOOTER_BAND = 28.dp
internal const val PAGE_TURN_MS = 220
internal val SCROLL_STEP_SPEC: androidx.compose.animation.core.AnimationSpec<Float> =
    androidx.compose.animation.core
        .tween(PAGE_TURN_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)

internal const val PREF_FONT_SIZE = "font_size"
internal const val PREF_LINE_SPACING = "line_spacing"
internal const val PREF_PARAGRAPH_SPACING = "paragraph_spacing_dp"
internal const val PREF_MARGIN_DP = "margin_dp"
internal const val PREF_THEME_INDEX = "theme_index"
internal const val PREF_LAST_LIGHT_THEME = "last_light_theme"
internal const val PREF_LAST_DARK_THEME = "last_dark_theme"
internal const val PREF_FONT_FAMILY = "font_family"
internal const val PREF_VOLUME_KEY_PAGING = "volume_key_paging"
internal const val PREF_PAGE_TURN = "page_turn_mode"
internal const val PREF_TAP_TURN = "tap_turn_mode"
internal const val PREF_INDENT = "paragraph_indent_em"
internal const val PREF_KEEP_SCREEN_ON = "keep_screen_on"
internal const val PREF_BRIGHTNESS = "reader_brightness"

internal fun readerFailureMessageRes(reason: BookLoadFailure): Int =
    when (reason) {
        BookLoadFailure.UNSUPPORTED_FORMAT -> R.string.reader_fail_unsupported_format
        BookLoadFailure.FILE_UNREADABLE -> R.string.reader_fail_unreadable
        BookLoadFailure.CORRUPTED -> R.string.reader_fail_corrupted
        BookLoadFailure.DRM_PROTECTED -> R.string.reader_fail_drm
        BookLoadFailure.FIXED_LAYOUT -> R.string.reader_fail_fixed_layout
        BookLoadFailure.DECODE_FAILED -> R.string.reader_fail_decode
    }
