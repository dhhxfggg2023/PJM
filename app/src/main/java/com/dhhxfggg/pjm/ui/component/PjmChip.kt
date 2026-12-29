package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.controlOutline

/**
 * 可选芯片（FilterChip）的唯一入口。
 *
 * ### 为什么需要它
 * `FilterChip` 未选中时默认用 `outlineVariant` 画边框，而那是**分隔线**色：
 * 浅色档 #C7E2F2 压在页面底上只有 **1.32:1**、深色档 #41586B 只有 **2.50:1**，
 * 都远低于 WCAG 1.4.11 对「能标识控件边界」的 3:1。
 * 未选中的芯片就只剩一个几乎看不见的圈 —— 用户不知道那是可点的按钮。
 *
 * 项目里多处 `FilterChip` 若各自决定样式，这个对比度问题
 * 不会「一次性修好」，而是每加一处就复发一次。收敛到这里之后，
 * 改一处就是改全部。
 *
 * ### 边框色为什么显式给 BorderStroke
 * `FilterChip` 的 `border` 参数类型是 [BorderStroke]，
 * **不是** `FilterChipDefaults.filterChipBorder()` 返回的 `ChipBorder`。
 * 传错类型时编译器会选中另一个重载、能编过，但边框被**静默忽略** ——
 * 边框仍是 2.57:1，肉眼根本看不出芯片有边界。
 *
 * @param selected 是否选中
 * @param onClick 点击回调
 * @param label 芯片文字
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PjmChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier.heightIn(min = ChipMinHeight),
        enabled = enabled,
        shape = AppShapes.pill,
        contentPadding = PaddingValues(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Tight),
        colors =
            FilterChipDefaults.filterChipColors(
                containerColor = androidx.compose.ui.graphics.Color.Transparent,
                labelColor = scheme.onSurfaceVariant,
                selectedContainerColor = scheme.primaryContainer,
                selectedLabelColor = scheme.onPrimaryContainer,
            ),
        border =
            BorderStroke(
                width = 1.dp,
                // 选中用主色（已有底色区分，边框只是强化）；
                // 未选中走「控件边界」档：需要看得出是个可点胶囊，但不用深中性灰
                // —— `outline` 的灰蓝色相与整套蓝色配色不是一套，夹在中间显得脏。
                color = if (selected) scheme.primary else controlOutline,
            ),
    )
}

private val ChipMinHeight = 36.dp
