package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmMotion
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 分段选择器：一排等宽选项，选中项底下有一块会**滑过去**的指示块。
 *
 * ### 为什么不用三个 FilterChip
 * 芯片的语义是「可多选的筛选项」：选中项一多，用户分不清「这三项是并列关系
 * 还是互斥关系」。而这里的三个选项是**互斥的同一个值**（允许 / 每次询问 / 拒绝），
 * 它本质是一个单选控件。分段选择器的外观天然表达了「这是同一件事的三个档」。
 *
 * ### 指示块为什么自己算位置
 * `Modifier.weight(1f)` 让每项等宽，于是指示块的位置就是「等分宽度 × 下标」，
 * 不需要 SubcomposeLayout 去量每个子项 —— 那会在每次重组时多一轮测量。
 *
 * 动画与底栏胶囊、卡片描边共用 [PjmMotion] 那套弹簧：
 * 同一界面里出现两种节奏的滑动会显得其中一个「卡了」。
 *
 * @param options 选项文案（2~4 项比较合适，再多文字会挤）
 * @param selectedIndex 当前选中项下标
 * @param onSelect 点某一项
 * @param dangerIndex 危险项的文案色（一般是「拒绝」或「允许删除」），null = 全部中性
 */
@Composable
fun PjmSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    dangerIndex: Int? = null,
) {
    if (options.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .height(SegmentHeight)
                .clip(AppShapes.inner)
                .background(scheme.surfaceVariant.copy(alpha = 0.35f))
                .padding(3.dp)
                .selectableGroup(),
    ) {
        val segmentWidth = maxWidth / options.size
        val thumbX by animateDpAsState(
            targetValue = segmentWidth * safeIndex,
            animationSpec = PjmMotion.selection(),
            label = "segmented-thumb",
        )
        // 指示块：比轨道略浅，靠「体块」而不是描边标出选中项
        Box(
            modifier =
                Modifier
                    .offset { IntOffset(thumbX.roundToPx(), 0) }
                    .width(segmentWidth)
                    .height(SegmentHeight - PjmSpacing.Tight)
                    .clip(AppShapes.inner)
                    .background(scheme.primaryContainer),
        )
        Row(modifier = Modifier.fillMaxWidth().height(SegmentHeight - PjmSpacing.Tight)) {
            options.forEachIndexed { index, label ->
                val selected = index == safeIndex
                val color by animateColorAsState(
                    targetValue =
                        when {
                            !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.45f)
                            selected && index == dangerIndex -> scheme.error
                            selected -> scheme.onPrimaryContainer
                            index == dangerIndex -> scheme.error.copy(alpha = 0.85f)
                            else -> scheme.onSurfaceVariant
                        },
                    animationSpec = PjmMotion.color(),
                    label = "segmented-label",
                )
                Box(
                    modifier =
                        Modifier
                            .width(segmentWidth)
                            .height(SegmentHeight - PjmSpacing.Tight)
                            .clip(RoundedCornerShape(AppShapes.bubble))
                            .selectable(
                                selected = selected,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = { onSelect(index) },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = PjmSpacing.Hair),
                    )
                }
            }
        }
    }
}

/** 控件总高：与设置页里开关行的高度接近，一列排下来不会忽高忽低 */
private val SegmentHeight = 40.dp
