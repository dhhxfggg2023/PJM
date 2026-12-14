package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.PresetSage
import com.dhhxfggg.pjm.ui.theme.iconTintOnBlock
import kotlin.math.absoluteValue

/**
 * 设置页各列表末尾的留白：底栏是浮在内容之上的透明胶囊，
 * 内容必须能滚到它下面，最后一项才不会被挡住。
 *
 * 若把内容区整体裁到胶囊上方，底栏那一条永远是空白壁纸，
 * 底栏会和下方内容割裂开。
 */
@Composable
internal fun SettingsBottomSpacer() {
    val inset =
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
            com.dhhxfggg.pjm.ui.component.BottomNavBarVerticalPadding * 2 +
            com.dhhxfggg.pjm.ui.component.BottomNavBarContentHeight +
            // 底栏上方还有一段渐隐区：留白不含它的话，最后一项会停在渐隐里，
            // 既看不清也点不到。
            com.dhhxfggg.pjm.ui.component.BottomNavBarTopFade
    Spacer(Modifier.height(inset))
}

@Composable
internal fun SettingsCategory(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small),
        // 与主页统一：同一套 surface @ 0.82，而不是另一套 surfaceVariant @ 0.78。
        // alpha 太低时，浅色花纹壁纸下卡片边界几乎不可见、文字发飘。
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)),
        shape = AppShapes.card,
    ) {
        Column(modifier = Modifier.padding(PjmSpacing.Small)) {
            Text(
                text = title,
                // 与主页统一：分组标题用克制的次级标签（小号、中性色、加字距），
                // 让内容而不是标题成为视觉重点。
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp,
                modifier = Modifier.padding(start = PjmSpacing.Normal, top = PjmSpacing.Compact, bottom = PjmSpacing.Tight),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            content()
        }
    }
}

/**
 * 设置项左侧的图标块 —— 与主页分类卡完全一致的视觉语言：
 * 彩色渐变圆角方块 + 图标。
 *
 * 主页是彩色块、设置页曾是裸图标，这是「设置页和主页不统一」最主要的来源。
 *
 * ## 颜色怎么来
 * 设置页有二十多个条目，逐个手写颜色既容易漏，新增条目时又会退回单色。
 * 因此颜色从图标名派生：同一个图标永远得到同一种颜色，不同图标大概率不同，
 * 新增条目自动获得配色。
 *
 * 调用方仍可通过 [accent] 显式指定（顶层四个入口用的就是语义色：
 * 外观=紫 / 入库=绿 / B站=粉 / 维护=橙）。
 */
@Composable
private fun SettingsIconBox(
    icon: ImageVector,
    accent: Color?,
) {
    // 只在显式指定时用固定色；否则按图标名从调色板里取。
    // 列表顺序刻意把冷暖色交错排布，避免相邻条目撞成同色。
    val palette =
        listOf(
            PresetDustyBlue,
            PresetSage,
            PresetAmber,
            PresetRose,
            PresetLavender,
            PresetForest,
            PresetBiliPink,
        )
    val color =
        accent ?: palette[(icon.name.hashCode().absoluteValue) % palette.size]

    Box(
        modifier =
            Modifier
                .size(PjmSpacing.IconBox)
                .clip(AppShapes.iconBox)
                .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.70f)))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = iconTintOnBlock(color), modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun SettingsOptionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = PjmSpacing.ScreenGutter, bottom = PjmSpacing.Hair, top = PjmSpacing.Small),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SettingsSwitch(
    icon: ImageVector,
    title: String,
    description: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    accent: Color? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(
                    MaterialTheme.shapes.medium,
                ).toggleable(value = checked, onValueChange = onCheckedChange, role = Role.Switch)
                .padding(horizontal = PjmSpacing.CardPadding, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIconBox(icon, accent)
        Spacer(modifier = Modifier.width(PjmSpacing.Roomy))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        // 配色收在 PjmSwitch 里：独立设置行与列表行尾的内嵌开关共用同一套，
        // 避免「改一处漏另一处」——这条以前真的发生过（两种开关长相不同）。
        PjmSwitch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SettingsButton(
    icon: ImageVector,
    title: String,
    description: String? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    accent: Color? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(
                    MaterialTheme.shapes.medium,
                ).combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = PjmSpacing.CardPadding, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsIconBox(icon, accent)
        Spacer(modifier = Modifier.width(PjmSpacing.Roomy))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            description?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // 不截断：说明文字放不下就换行。用 maxLines + Ellipsis 截断时，
                    // 长一点的说明只剩前半句，等于没写。
                )
            }
        }
        Icon(
            Lucide.ChevronRight,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun SettingsStepper(
    icon: ImageVector,
    title: String,
    description: String? = null,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float> =
        0f..1f,
    step: Float = 0.05f,
    onValueChange: (Float) -> Unit,
) {
    var sliderValue by remember(value) { mutableFloatStateOf(value) }
    Column(modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = 13.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsIconBox(icon, null)
            Spacer(modifier = Modifier.width(PjmSpacing.Roomy))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                description?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(text = "%.2f".format(sliderValue), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                val newValue = (sliderValue - step).coerceIn(valueRange)
                sliderValue = newValue
                onValueChange(newValue)
            }) { Icon(Lucide.Minus, stringResource(R.string.cd_decrease)) }
            PjmSlider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                onValueChangeFinished = { onValueChange(sliderValue) },
                valueRange = valueRange,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = {
                val newValue = (sliderValue + step).coerceIn(valueRange)
                sliderValue = newValue
                onValueChange(newValue)
            }) { Icon(Lucide.Plus, stringResource(R.string.cd_increase)) }
        }
    }
}
