package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.FileListItem
import kotlinx.coroutines.delay

/**
 * 拖动滑块时显示的日期标签：取目标位置所在文件（或所在日期分组）的日期。
 */
internal fun scrubLabelAt(
    items: List<FileListItem>,
    fraction: Float,
): String {
    if (items.isEmpty()) return ""
    val index = ((items.size - 1) * fraction).toInt().coerceIn(0, items.lastIndex)
    for (i in index downTo 0) {
        when (val item = items[i]) {
            is FileListItem.FileItem -> return FileUtils.formatFileTime(item.entity.lastModified).substringBefore(' ')
            is FileListItem.Header -> return item.date.substringBefore(' ')
        }
    }
    return ""
}

/**
 * 快速滚动滑条：右侧细轨道 + 可拖动滑块。
 *
 * 三段式行为：
 * 1. 平时完全隐藏（alpha 0、不接管触摸），不挡列表、不误触；
 * 2. 列表一开始滚动就淡入，停手约 0.9 秒后淡出；
 * 3. 只有从滑块本身开始拖才会移动 —— 点轨道其它位置不会把进度「跳」过去。
 */
@Composable
internal fun BoxScope.QuickScrollScrubber(
    totalItems: Int,
    scrollActive: Boolean,
    scrollFraction: () -> Float,
    onScrubToFraction: (Float) -> Unit,
    scrubLabel: (Float) -> String = { "" },
) {
    if (totalItems <= 1) return
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(scrollActive, dragging) {
        if (scrollActive || dragging) {
            shown = true
        } else {
            delay(900)
            shown = false
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(160),
        label = "quickScrollAlpha",
    )
    // 组合期不在 lambda 里直读 layoutInfo：滚动时它每帧都变，会把滑轨每帧重组。
    // 用 derivedStateOf 按「算出来的比例」去重，只有比例真的变了才重组；
    // scrollFraction 由调用方每帧重建 lambda，所以用 rememberUpdatedState 保持最新。
    val currentScrollFraction = rememberUpdatedState(scrollFraction)
    val liveFraction by remember {
        derivedStateOf { currentScrollFraction.value().coerceIn(0f, 1f) }
    }
    val thumbHeight = 48.dp
    val fraction = if (dragging) dragFraction else liveFraction
    val scrubDescription = stringResource(R.string.cd_adjust_slider)
    // 隐藏时彻底不挂手势，触摸直接落到下面的列表上；
    // 无障碍语义同样只在展开时挂上，避免读屏在列表里读出一条看不见的滑条。
    val semanticsModifier =
        if (shown) {
            Modifier
                .focusable()
                .semantics {
                    contentDescription = scrubDescription
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    setProgress { target ->
                        onScrubToFraction(target.coerceIn(0f, 1f))
                        true
                    }
                }
        } else {
            Modifier
        }
    val gestureModifier =
        if (!shown) {
            Modifier
        } else {
            Modifier.pointerInput(totalItems) {
                val thumbPx = thumbHeight.toPx()
                val slopPx = 16.dp.toPx()
                val travelPx = (size.height - thumbPx).coerceAtLeast(1f)
                detectDragGestures(
                    onDragStart = { offset ->
                        val current = scrollFraction().coerceIn(0f, 1f)
                        val top = travelPx * current
                        // 命中滑块（含容差）才进入拖动
                        if (offset.y >= top - slopPx && offset.y <= top + thumbPx + slopPx) {
                            dragging = true
                            dragFraction = current
                        }
                    },
                    onDrag = { change, _ ->
                        if (dragging) {
                            change.consume()
                            // 手指按在滑块中心时，轨道顶=0、底=1；不再需要把手指顶到屏幕边缘才到 100%
                            dragFraction = ((change.position.y - thumbPx / 2f) / travelPx).coerceIn(0f, 1f)
                            onScrubToFraction(dragFraction)
                        }
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                )
            }
        }
    BoxWithConstraints(
        modifier =
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                // 上下留出安全距，避开屏幕底边与系统手势区，滑块拖到底也能稳稳抓住
                .padding(vertical = PjmSpacing.Large)
                .width(26.dp)
                .alpha(alpha)
                .then(semanticsModifier)
                .then(gestureModifier),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .width(3.dp)
                .align(Alignment.Center)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.outline.copy(alpha = if (dragging) 0.45f else 0.28f)),
        )
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 5.dp)
                .offset(y = (maxHeight - thumbHeight) * fraction)
                .width(PjmSpacing.ScreenGutter)
                .height(thumbHeight)
                .clip(AppShapes.card)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)),
        )
        // 拖动时旁边冒一个小气泡，告诉你现在滑到哪一段时间了；松手立刻消失
        if (dragging) {
            val label = scrubLabel(fraction)
            if (label.isNotEmpty()) {
                Surface(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(
                                // 气泡贴近滑条左侧，字号 14sp，保证单行可读
                                x = (-40).dp,
                                y =
                                    ((maxHeight - thumbHeight) * fraction)
                                        .coerceIn(0.dp, (maxHeight - 40.dp).coerceAtLeast(0.dp)),
                            )
                            // 必须用 requiredWidthIn：气泡挂在 26dp 宽的滑条里，普通 widthIn 会被父约束
                            // 压到只剩几十 dp，只够显示一个字
                            .requiredWidthIn(max = 160.dp),
                    shape = AppShapes.item,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f),
                    shadowElevation = 4.dp,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = PjmSpacing.Compact, vertical = PjmSpacing.Hair),
                    )
                }
            }
        }
    }
}
