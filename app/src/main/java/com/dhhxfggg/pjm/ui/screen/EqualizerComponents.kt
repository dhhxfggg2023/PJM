package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlin.math.roundToInt

// 均衡器页面的子组件：步进行、删除确认弹窗、读数格式化。
// 与 [SettingsAudioSection.kt] 分开只为控制单文件规模；它们共享同一份设计令牌与统一组件。

/**
 * 一行的「− 值 +」步进器：替代原来的横向滑条。
 *
 * 横条点一下就会跳到手指位置，很容易误触；步进器只有明确的 −/+ 两个命中区，
 * 点到中间的文字不会改值。每次一格、立刻写入 AudioSettings，播放中即时生效。
 * 到边界时对应按钮置灰，避免「点了没反应」的困惑。
 */
@Composable
internal fun AudioStepperRow(
    label: String,
    valueText: String,
    onStep: (Int) -> Unit,
    canDecrease: Boolean = true,
    canIncrease: Boolean = true,
    enabled: Boolean = true,
    labelEnabled: Boolean = true,
    valueTextMinWidth: Dp = PjmSpacing.IconBox,
) {
    val decreaseLabel = stringResource(R.string.cd_decrease)
    val increaseLabel = stringResource(R.string.cd_increase)
    val labelColor =
        if (labelEnabled) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = labelColor,
            modifier = Modifier.weight(1f),
        )
        PjmIconButton(
            icon = Lucide.Minus,
            contentDescription = decreaseLabel,
            onClick = { onStep(-1) },
            enabled = enabled && canDecrease,
            containerSize = PjmSpacing.IconBox,
            iconSize = PjmIconSize.Button,
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else labelColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.widthIn(min = valueTextMinWidth),
        )
        PjmIconButton(
            icon = Lucide.Plus,
            contentDescription = increaseLabel,
            onClick = { onStep(1) },
            enabled = enabled && canIncrease,
            containerSize = PjmSpacing.IconBox,
            iconSize = PjmIconSize.Button,
        )
    }
}

/** 带符号的整数值（不含单位）：+3 / 0 / -5。用来嵌入自带单位的文案（如 dBFS）。 */
internal fun formatSignedNumber(db: Double): String {
    val rounded = db.roundToInt()
    return if (rounded > 0) "+$rounded" else "$rounded"
}

/** 带符号的 dB 读数：+3 dB / 0 dB / -5 dB */
internal fun formatSignedDb(db: Double): String = "${formatSignedNumber(db)} dB"

/** 删除自订预设的二次确认：删除不影响当前正在听的曲线（保留为未保存草稿） */
@Composable
internal fun PjmConfirmDeletePresetDialog(
    preset: AudioPreset,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.eq_preset_delete_title),
        confirmButton = {
            DangerConfirmButton(
                text = stringResource(R.string.action_delete),
                onClick = onConfirm,
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    ) {
        Text(
            text = stringResource(R.string.eq_preset_delete_message, preset.name),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
