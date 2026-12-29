package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 进度指示的统一入口 —— 常规（非播放器）进度的唯一出处。
 *
 * 通知横幅、备份、传输、密码强度这类**常规进度**一律走这里。
 *
 * ### 为什么自绘轨道而不用 Material LinearProgressIndicator
 * 实拍发现 Material3 新版 LinearProgressIndicator 在 progress = 0f 时会把 stopIndicator 画成
 * 一颗孤立的小圆点，而 trackColor 默认半透明导致整条轨道几乎看不见，看起来像「进度条坏了只剩一个点」。
 * 这里直接用圆角轨道 + 圆角进度段自绘，保留完整的 progressBarRangeInfo 无障碍语义，
 * 0% 是干净的完整轨道、进行中是清晰的圆角进度条。
 *
 * @param progress 0..1；传 null 表示不确定进度（转圈式来回扫）
 */
@Composable
fun PjmLinearProgress(
    modifier: Modifier = Modifier,
    progress: Float? = null,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    height: Dp? = null,
) {
    val barHeight = height ?: DefaultBarHeight
    if (progress == null) {
        // 不确定进度仍用 Material 的 indeterminate 实现，但去掉 stop 圆点
        androidx.compose.material3.LinearProgressIndicator(
            modifier = modifier.height(barHeight),
            color = color,
            trackColor = trackColor,
        )
        return
    }
    val fraction = progress.coerceIn(0f, 1f)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(barHeight)
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) },
    ) {
        Box(
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .height(barHeight)
                    .clip(CircleShape)
                    .background(trackColor),
        )
        if (fraction > 0f) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxWidth(fraction)
                        .height(barHeight)
                        .clip(CircleShape)
                        .background(color),
            )
        }
    }
}

private val DefaultBarHeight = 4.dp

/**
 * 环形进度条。
 *
 * @param progress 0..1；传 null 表示不确定进度（无限转圈）。
 * @param size 外径。默认 24dp；行内小号（如「检测中」按钮旁）传 16dp。
 * @param strokeWidth 线宽。默认按 [size] 的 1/8 推导，小尺寸不会显得过粗。
 */
@Composable
fun PjmCircularProgress(
    modifier: Modifier = Modifier,
    progress: Float? = null,
    size: Dp = 24.dp,
    strokeWidth: Dp = (size.value / 8f).dp,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    if (progress == null) {
        CircularProgressIndicator(
            modifier = modifier.size(size),
            color = color,
            strokeWidth = strokeWidth,
        )
    } else {
        CircularProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = modifier.size(size),
            color = color,
            strokeWidth = strokeWidth,
        )
    }
}
