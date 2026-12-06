package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 进度指示的统一入口 —— 常规（非播放器）进度的唯一出处。
 *
 * 通知横幅、备份、传输、密码强度这类**常规进度**一律走这里。
 *
 * 播放进度条（`PlayerProgressBar`，可拖动）与滑杆（`PjmSlider`）是**不同的大类**，
 * 形态与交互都与普通进度不同，不需要合并 —— 只要每类各自只有一个实现。
 * 但这不等于「自绘的就可以乱写」：同类进度若出现两套画法，仍然要收口。
 *
 * ---
 *
 * 线性进度条 —— 常规进度的默认形态。
 *
 * @param progress 0..1；传 null 表示不确定进度（转圈式来回扫）
 * @param trackColor 轨道色。默认 `surfaceVariant @ 40%`；密码强度条这类
 *   需要「轨道跟随指示色」的场景可以显式传入。
 * @param height 明确指定高度时用它，否则沿用 Material 默认厚度。
 */
@Composable
fun PjmLinearProgress(
    modifier: Modifier = Modifier,
    progress: Float? = null,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
    trackColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
    height: Dp? = null,
) {
    val sized = if (height != null) modifier.height(height) else modifier
    if (progress == null) {
        LinearProgressIndicator(
            modifier = sized,
            color = color,
            trackColor = trackColor,
        )
    } else {
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = sized,
            color = color,
            trackColor = trackColor,
        )
    }
}

/**
 * 环形进度条。
 *
 * @param progress 0..1；传 null 表示不确定进度（无限转圈）。
 *   两者的视觉语义不同：确定进度要让用户看到「还剩多少」，
 *   不确定进度只表示「在忙」。
 * @param size 外径。默认 24dp；行内小号（如「检测中」按钮旁）传 16dp。
 * @param strokeWidth 线宽。默认按 [size] 的 1/8 推导，小尺寸不会显得过粗。
 */
@Composable
fun PjmCircularProgress(
    modifier: Modifier = Modifier,
    progress: Float? = null,
    size: Dp = 24.dp,
    strokeWidth: Dp = (size.value / 8f).dp,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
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
