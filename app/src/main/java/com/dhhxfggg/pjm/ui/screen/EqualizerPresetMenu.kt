package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.ChevronDown
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/** 预设菜单的一行：展示名、选中标记与真实预设对象。 */
internal data class EqualizerPresetMenuItem(
    val id: String,
    val label: String,
    val preset: AudioPreset,
    val selected: Boolean,
)

/**
 * 把内建预设与自定义预设合成一份有序菜单项（内建在前、自定义在后）。
 * 纯函数：[builtinLabels] 由界面在组合期用 stringResource 预先取好传入，
 * 这样菜单顺序、选中态与命名口径都能被单测直接覆盖，不依赖 Activity。
 */
internal fun equalizerPresetMenuItems(
    state: AudioSettings.State,
    builtinLabels: Map<String, String>,
): List<EqualizerPresetMenuItem> =
    (AudioPresets.BUILTINS + state.customPresets).map { preset ->
        EqualizerPresetMenuItem(
            id = preset.id,
            label = if (preset.builtin) builtinLabels[preset.id].orEmpty() else preset.name,
            preset = preset,
            selected = state.selectedPresetId == preset.id,
        )
    }

/** 只用于切换的下拉：内建 + 自定义都在一处，管理入口由页面上的独立按钮承担。 */
@Composable
internal fun EqualizerPresetMenu(
    items: List<EqualizerPresetMenuItem>,
    expanded: Boolean,
    onExpandChange: (Boolean) -> Unit,
    onSelect: (AudioPreset) -> Unit,
) {
    val current = items.firstOrNull { it.selected }
    val triggerLabel =
        if (current == null) {
            stringResource(R.string.eq_preset_custom_draft)
        } else {
            stringResource(R.string.eq_preset_menu_trigger, current.label)
        }
    val currentMark = stringResource(R.string.eq_preset_menu_current)
    Box {
        TonalActionButton(
            text = triggerLabel,
            trailingIcon = Lucide.ChevronDown,
            onClick = { onExpandChange(true) },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandChange(false) }) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (item.selected) "$currentMark ${item.label}" else item.label,
                            maxLines = 1,
                        )
                    },
                    onClick = {
                        onExpandChange(false)
                        onSelect(item.preset)
                    },
                )
            }
        }
    }
}

/** 自定义预设集中管理：每行都能切换、重命名、删除，不再把入口埋到第 11 项之后。 */
@Composable
internal fun EqualizerPresetManagerDialog(
    customPresets: List<AudioPreset>,
    selectedPresetId: String,
    onSelect: (AudioPreset) -> Unit,
    onRename: (AudioPreset) -> Unit,
    onDelete: (AudioPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val renameLabel = stringResource(R.string.eq_preset_rename_action)
    val deleteLabel = stringResource(R.string.eq_preset_delete_action)
    val currentMark = stringResource(R.string.eq_preset_menu_current)
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.eq_preset_manage),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.action_done), onClick = onDismiss)
        },
    ) {
        if (customPresets.isEmpty()) {
            Text(
                text = stringResource(R.string.eq_preset_none_custom),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(PjmSpacing.Normal),
            )
        } else {
            LazyColumn(modifier = Modifier.heightIn(max = PjmSpacing.ManagerListMaxHeight)) {
                items(customPresets, key = { it.id }) { preset ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Hair),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextActionButton(
                            text = if (preset.id == selectedPresetId) "$currentMark ${preset.name}" else preset.name,
                            onClick = { onSelect(preset) },
                            icon = null,
                            modifier = Modifier.weight(1f),
                        )
                        TextActionButton(text = renameLabel, onClick = { onRename(preset) })
                        TextActionButton(text = deleteLabel, onClick = { onDelete(preset) })
                    }
                }
            }
        }
    }
}
