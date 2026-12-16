package com.dhhxfggg.pjm.ui.screen

import androidx.compose.runtime.Composable
import com.dhhxfggg.pjm.domain.reader.BookDocument

/** 源段落下标 → 展示下标（按分页结果映射；找不到时退回最后一页）。 */
internal fun readerDisplayIndexOf(
    layout: PaginatedLayout,
    source: Int,
): Int {
    val idx = firstSourceAtLeast(layout.sourceOfDisplay, source)
    return if (idx >= 0) idx else layout.displayParagraphs.lastIndex.coerceAtLeast(0)
}

/**
 * 阅读器的三个层内全屏面板：设置、目录、搜索。
 *
 * 从 ReaderScreen 拆出；可见性仍由 ReaderScreen 的 BackHandler 优先消费，
 * 面板只按传入的开关渲染并回调关闭/跳转。
 */
@Suppress("LongParameterList")
@Composable
internal fun ReaderPanels(
    prefs: android.content.SharedPreferences,
    visible: Boolean,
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
    currentBook: BookDocument?,
    layout: PaginatedLayout?,
    currentParagraph: Int,
    bookmarks: Set<Int>,
    showToc: Boolean,
    showSearch: Boolean,
    onJumpToSource: (Int) -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onCloseToc: () -> Unit,
    onCloseSearch: () -> Unit,
    onCloseSettings: () -> Unit,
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
) {
    ReaderSettingsOverlay(
        visible = visible,
        prefs = prefs,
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
        onFontSize = onFontSize,
        onLineSpacing = onLineSpacing,
        onParagraphSpacing = onParagraphSpacing,
        onMargin = onMargin,
        onTheme = onTheme,
        onFontFamily = onFontFamily,
        onVolumeKeyPaging = onVolumeKeyPaging,
        onKeepScreenOn = onKeepScreenOn,
        onBrightness = onBrightness,
        onIndent = onIndent,
        onPageTurnMode = onPageTurnMode,
        onTapTurnMode = onTapTurnMode,
        onReset = onReset,
        onBack = onCloseSettings,
    )
    if (showToc && currentBook != null) {
        ReaderTocPage(
            chapters = currentBook.chapters,
            paragraphs = currentBook.paragraphs,
            bookmarks = bookmarks.sorted(),
            currentParagraph = currentParagraph,
            pageStarts = layout?.starts.orEmpty(),
            pageCount = (layout?.pageCount ?: 1).coerceAtLeast(1),
            isVerticalMode = pageTurnMode == PageTurnMode.Vertical || layout?.isFullBook != true,
            displayIndexOf = { src -> layout?.let { readerDisplayIndexOf(it, src) } ?: src },
            onJumpToParagraph = { paragraph ->
                onCloseToc()
                onJumpToSource(paragraph)
            },
            onToggleBookmark = onToggleBookmark,
            onBack = onCloseToc,
        )
    }
    if (showSearch && currentBook != null) {
        ReaderSearchPage(
            book = currentBook,
            onJumpToParagraph = onJumpToSource,
            onBack = onCloseSearch,
        )
    }
}
