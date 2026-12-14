package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Minus
import com.composables.icons.lucide.Moon
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.RotateCcw
import com.composables.icons.lucide.Sun
import com.composables.icons.lucide.Volume2
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.PjmTopBar
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import java.util.Locale

/**
 * 阅读设置**页**（不是浮层）。
 *
 * ### 为什么不再用底部浮层
 * 应用的设置是「一页一页」的：同样的 `SettingsCategory` 卡片、同样的
 * `SettingsSwitch` / `SettingsButton` / `PjmChip` 行、同样的返回箭头。
 * 阅读设置却另造了一个 `ModalBottomSheet`：圆角浮窗 + 自定义排版 + 自己的控件语言，
 * 于是它看起来像别的应用弹出来的东西 —— 用户的原话是「像浮窗的玩意儿」。
 *
 * 现在它就是**设置的一页**：同一套卡片、同一套行控件、同一个返回箭头。
 * 只有「配色色块」和「实时预览」是这一页独有的 —— 它们表达的是颜色与排版本身，
 * 换成开关或芯片反而说不清。
 */
@Composable
internal fun ReaderSettingsPage(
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
    // 整页不透明底。
    //
    // 之前这一页没有背景，于是阅读器的正文从底下透上来 —— 目录、开关说明与正文
    // 叠在一起，用户的原话是「背景是透明的，看不清字」。
    // 它现在是一页（不是浮层），就必须像设置页一样有底色；
    // 真正的磨砂/背景模糊要给 Compose 拿到底层图层，代价远高于收益，
    // 这里用**完全不透明**的主题底色，可读性优先。
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        PjmTopBar(
            title = stringResource(R.string.reader_settings_title),
            onBack = onBack,
        )
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = PjmSpacing.Panel),
        ) {
            SettingsCategory(title = stringResource(R.string.reader_cat_appearance)) {
                SettingsSwitch(
                    icon = Lucide.Sun,
                    title = stringResource(R.string.reader_brightness_system),
                    description = stringResource(R.string.reader_brightness_system_desc),
                    checked = brightness < 0f,
                    onCheckedChange = { follow -> onBrightness(if (follow) -1f else 0.6f) },
                )
                if (brightness >= 0f) {
                    BrightnessRow(brightness = brightness, onBrightness = onBrightness)
                }
                SettingsOptionLabel(stringResource(R.string.reader_colors))
                ThemeSwatches(selected = themeIndex, onSelect = onTheme)
                Spacer(Modifier.height(PjmSpacing.Small))
                SettingsOptionLabel(stringResource(R.string.reader_font_family))
                Row(
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter).padding(bottom = PjmSpacing.Compact),
                    horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                ) {
                    ReaderFontFamily.entries.forEach { font ->
                        PjmChip(
                            selected = font == fontFamily,
                            onClick = { onFontFamily(font) },
                            label = stringResource(font.labelRes),
                        )
                    }
                }
            }

            SettingsCategory(title = stringResource(R.string.reader_section_typography)) {
                Spacer(Modifier.height(PjmSpacing.Small))
                ReaderStylePreview(
                    fontFamily = fontFamily,
                    fontSize = fontSize,
                    lineSpacing = lineSpacing,
                    paragraphSpacingDp = paragraphSpacingDp,
                    indentEm = indentEm,
                    themeIndex = themeIndex,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Normal),
                )
                Spacer(Modifier.height(PjmSpacing.Small))
                StepperRow(
                    stringResource(R.string.reader_font_size),
                    fontSize.toInt().toString(),
                    { onFontSize((fontSize - 1f).coerceAtLeast(12f)) },
                    { onFontSize((fontSize + 1f).coerceAtMost(32f)) },
                )
                StepperRow(
                    stringResource(R.string.reader_line_height),
                    String.format(Locale.US, "%.1f×", lineSpacing),
                    { onLineSpacing(((lineSpacing * 10).toInt() - 1).coerceAtLeast(12) / 10f) },
                    { onLineSpacing(((lineSpacing * 10).toInt() + 1).coerceAtMost(26) / 10f) },
                )
                StepperRow(
                    stringResource(R.string.reader_paragraph_spacing),
                    "${paragraphSpacingDp}dp",
                    { onParagraphSpacing((paragraphSpacingDp - 2).coerceAtLeast(0)) },
                    { onParagraphSpacing((paragraphSpacingDp + 2).coerceAtMost(24)) },
                )
                StepperRow(
                    stringResource(R.string.reader_margins),
                    "${marginDp}dp",
                    { onMargin((marginDp - 2).coerceAtLeast(8)) },
                    { onMargin((marginDp + 2).coerceAtMost(40)) },
                )
                StepperRow(
                    stringResource(R.string.reader_paragraph_indent),
                    if (indentEm <= 0) stringResource(R.string.reader_indent_none) else stringResource(R.string.reader_indent_value, indentEm),
                    { onIndent((indentEm - 1).coerceAtLeast(0)) },
                    { onIndent((indentEm + 1).coerceAtMost(4)) },
                )
            }

            SettingsCategory(title = stringResource(R.string.reader_cat_paging)) {
                SettingsOptionLabel(stringResource(R.string.reader_page_turn))
                Row(
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter),
                    horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                ) {
                    PageTurnMode.entries.forEach { mode ->
                        PjmChip(
                            selected = mode == pageTurnMode,
                            onClick = { onPageTurnMode(mode) },
                            label = stringResource(mode.labelRes),
                        )
                    }
                }
                if (pageTurnMode == PageTurnMode.Horizontal) {
                    SettingsOptionLabel(stringResource(R.string.reader_tap_mode))
                    Row(
                        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter).padding(bottom = PjmSpacing.Compact),
                        horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                    ) {
                        TapTurnMode.entries.forEach { mode ->
                            PjmChip(
                                selected = mode == tapTurnMode,
                                onClick = { onTapTurnMode(mode) },
                                label = stringResource(mode.labelRes),
                            )
                        }
                    }
                }
            }

            SettingsCategory(title = stringResource(R.string.reader_cat_misc)) {
                SettingsSwitch(
                    icon = Lucide.Volume2,
                    title = stringResource(R.string.reader_volume_key_paging),
                    checked = volumeKeyPaging,
                    onCheckedChange = onVolumeKeyPaging,
                )
                SettingsSwitch(
                    icon = Lucide.Moon,
                    title = stringResource(R.string.reader_keep_screen_on),
                    checked = keepScreenOn,
                    onCheckedChange = onKeepScreenOn,
                )
                SettingsButton(
                    icon = Lucide.RotateCcw,
                    title = stringResource(R.string.reader_reset_layout),
                    onClick = onReset,
                )
            }
        }
    }
}

/** 亮度滑杆：与设置页里的 `SettingsStepper` 同一副骨架，只是数值换成百分比 */
@Composable
private fun BrightnessRow(
    brightness: Float,
    onBrightness: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Lucide.Sun,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(PjmIconSize.Button),
        )
        Spacer(Modifier.width(PjmSpacing.Small))
        Box(modifier = Modifier.weight(1f)) {
            PjmSlider(
                value = brightness.coerceIn(0.05f, 1f),
                valueRange = 0.05f..1f,
                onValueChange = onBrightness,
            )
        }
        Spacer(Modifier.width(PjmSpacing.Small))
        Text(
            text = "${(brightness.coerceIn(0.05f, 1f) * 100).toInt()}%",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(48.dp),
            textAlign = TextAlign.End,
        )
    }
}

/**
 * 实时预览：按当前排版参数画两段示例文字。
 *
 * 背景与文字色取自**阅读配色**而不是应用主题 —— 选「纸黄」时这张卡必须已经是纸黄，
 * 否则它给的是错误信息。
 */
@Composable
private fun ReaderStylePreview(
    fontFamily: ReaderFontFamily,
    fontSize: Float,
    lineSpacing: Float,
    paragraphSpacingDp: Int,
    indentEm: Int,
    themeIndex: Int,
    modifier: Modifier = Modifier,
) {
    val theme = READER_THEMES[themeIndex.coerceIn(READER_THEMES.indices)]
    val fg = Color(theme.foreground)
    val bodyStyle =
        TextStyle(
            color = fg,
            fontFamily = fontFamily.composeFont,
            fontSize = fontSize.sp,
            // 与阅读页同一算法：字号 × 倍数
            lineHeight = (fontSize * lineSpacing).sp,
            textIndent = TextIndent(firstLine = indentEm.em),
        )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = AppShapes.inner,
        color = Color(theme.background),
        border = BorderStroke(PjmStroke.Hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(horizontal = PjmSpacing.Roomy, vertical = PjmSpacing.Normal)) {
            Text(
                text = stringResource(R.string.reader_settings_preview),
                style = MaterialTheme.typography.labelSmall,
                color = fg.copy(alpha = 0.55f),
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            Text(text = stringResource(R.string.reader_settings_preview_text), style = bodyStyle)
            Spacer(Modifier.height(paragraphSpacingDp.dp))
            Text(text = stringResource(R.string.reader_settings_preview_text2), style = bodyStyle)
        }
    }
}

/** 配色色块：选中的那一个在圈内画对勾，而不是只加粗描边 */
@Composable
private fun ThemeSwatches(
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        READER_THEMES.forEachIndexed { index, theme ->
            val isSelected = index == selected
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier =
                        Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color(theme.background))
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) scheme.primary else scheme.outlineVariant,
                                shape = CircleShape,
                            ).clickable { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Lucide.Check,
                            contentDescription = null,
                            tint = Color(theme.foreground),
                            modifier = Modifier.size(PjmIconSize.Button),
                        )
                    }
                }
                Spacer(Modifier.height(PjmSpacing.Hair))
                Text(
                    text = stringResource(theme.nameRes),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) scheme.primary else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 步进行：左标签、右「− 值 +」。
 *
 * 数值列固定宽度并居中：字号 18→32、行距 1.2×→2.6×、边距 8dp→40dp
 * 的文字宽度差很多，不给固定宽度时加减按钮会左右横跳。
 */
@Composable
internal fun StepperRow(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PjmSpacing.Normal)
                .heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        StepButton(icon = Lucide.Minus, contentDescription = stringResource(R.string.cd_decrease), onClick = onMinus)
        Text(
            text = valueText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(58.dp),
            textAlign = TextAlign.Center,
        )
        StepButton(icon = Lucide.Plus, contentDescription = stringResource(R.string.cd_increase), onClick = onPlus)
    }
}

@Composable
private fun StepButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(PjmIconSize.Button),
        )
    }
}
