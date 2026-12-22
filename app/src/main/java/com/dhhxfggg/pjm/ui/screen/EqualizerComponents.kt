package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlin.math.roundToInt

// 均衡器页面的子组件：自订预设行、删除确认、频段推子、读数格式化、内建名称映射。
// 与 [SettingsAudioSection.kt] 分开只为控制单文件规模；它们共享同一份设计令牌与统一组件。

/**
 * 一个频段：名字在左、推子占满中间、增益读数在右。
 *
 * 读数与圆点必须说同一件事，所以数值走 `roundToInt()` 而不是 `toInt()`。
 * 拖动过程中每次变化都立即写入 AudioSettings：正在播放的处理器下一个缓冲区就生效，
 * 不需要等松手；曲线与读数同步更新。
 */
@Composable
internal fun BandSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float> = -EqualizerSpec.GAIN_LIMIT_DB.toFloat()..EqualizerSpec.GAIN_LIMIT_DB.toFloat(),
) {
    val db = value.roundToInt()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(PjmSpacing.ListRowHeight),
        )
        PjmSlider(
            value = value,
            valueRange = range,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f).padding(horizontal = PjmSpacing.Small),
        )
        Text(
            text = formatSignedDb(db.toDouble()),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.width(PjmSpacing.IconBox),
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

/**
 * 自订预设行：点击套用；右侧铅笔重命名、垃圾桶删除（需二次确认）。
 */
@Composable
internal fun CustomPresetRow(
    preset: AudioPreset,
    selected: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val renameLabel = stringResource(R.string.eq_preset_rename)
    val deleteLabel = stringResource(R.string.eq_preset_delete)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro)
                .semantics { role = Role.RadioButton },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(vertical = PjmSpacing.Compact)
                    .semantics(mergeDescendants = true) { contentDescription = preset.name },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PjmChip(
                selected = selected,
                onClick = onSelect,
                label = preset.name,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        PjmIconButton(
            icon = Lucide.Pencil,
            contentDescription = renameLabel,
            onClick = onRename,
            containerSize = PjmSpacing.ListRowHeight,
            iconSize = PjmSpacing.Normal,
        )
        PjmIconButton(
            icon = Lucide.Trash2,
            contentDescription = deleteLabel,
            onClick = onDelete,
            danger = true,
            containerSize = PjmSpacing.ListRowHeight,
            iconSize = PjmSpacing.Normal,
        )
    }
}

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

/**
 * 内建预设 id → 本地化名称资源。
 * 新增内建预设时 [when] 必须补分支，否则编译失败。
 */
internal fun builtinPresetLabelRes(id: String): Int =
    when (id) {
        "builtin_flat" -> R.string.eq_preset_flat
        "builtin_pop" -> R.string.eq_preset_pop
        "builtin_rock" -> R.string.eq_preset_rock
        "builtin_jazz" -> R.string.eq_preset_jazz
        "builtin_classical" -> R.string.eq_preset_classical
        "builtin_vocal" -> R.string.eq_preset_vocal
        "builtin_bass" -> R.string.eq_preset_bass
        "builtin_treble" -> R.string.eq_preset_treble
        "builtin_electronic" -> R.string.eq_preset_electronic
        "builtin_night" -> R.string.eq_preset_night
        else -> R.string.eq_preset_flat
    }
