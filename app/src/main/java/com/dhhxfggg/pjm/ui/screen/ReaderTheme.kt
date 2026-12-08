package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.dhhxfggg.pjm.R

// 阅读器的配色方案与翻页方式。
//
// 这两组类型同时被主界面与设置面板引用，单独成文件后
// 改配色或翻页手感不需要动分页与渲染逻辑。

/** 阅读器配色方案 */
internal data class ReaderTheme(
    @androidx.annotation.StringRes val nameRes: Int,
    val background: Long,
    val foreground: Long,
)

/** 常用阅读配色：夜间、纸黄、护眼、纯白、深蓝、高对比 */
internal val READER_THEMES =
    listOf(
        ReaderTheme(R.string.reader_theme_night, 0xFF0D0D0F, 0xFFE7E2D6),
        ReaderTheme(R.string.reader_theme_paper, 0xFFF6EFE3, 0xFF3B332A),
        ReaderTheme(R.string.reader_theme_eye, 0xFFCCE8CF, 0xFF20301F),
        ReaderTheme(R.string.reader_theme_white, 0xFFFFFFFF, 0xFF1D1D1F),
        ReaderTheme(R.string.reader_theme_navy, 0xFF14202E, 0xFFC9D6E3),
        ReaderTheme(R.string.reader_theme_contrast, 0xFF000000, 0xFFFFFFFF),
    )

/**
 * 翻页方式。
 *
 * 目前只放出两档真实可用的手感：瞬时与滑动。
 *
 * ### 为什么没有「仿真翻页」
 * 纸书翻卷效果需要用双页位图预渲染 + 曲线折叠遮罩 + 实时阴影自己实现，
 * 是独立的一块工作量。在它真正做出来之前**不放进选项**——
 * 给用户一个叫「仿真」但实际只是普通平移动画的选项，比没有这个选项更糟。
 * 等实现完成后再作为第三档放出（[PageTurnMode] 已预留扩展位）。
 */
internal enum class PageTurnMode(
    @androidx.annotation.StringRes val labelRes: Int,
) {
    /** 瞬时切换：无任何动画，最省电，翻页最快 */
    Instant(R.string.reader_page_turn_instant),

    /** 滑动：左右拖动跟手，松手吸附到相邻页 */
    Slide(R.string.reader_page_turn_slide),
    ;

    companion object {
        fun fromName(name: String?): PageTurnMode = entries.firstOrNull { it.name == name } ?: Slide
    }
}
