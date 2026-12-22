package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.ChevronDown
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.TonalActionButton

/** 预设菜单的一行：展示名、选中标记与真实预设对象。 */
internal data class EqualizerPresetMenuItem(
    val id: String,
    val label: String,
    val preset: AudioPreset,
    val selected: Boolean,
)

/**
 * 把内建预设与自订预设合成一份有序菜单项（内建在前、自订在后）。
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

/**
 * 预设下拉选择器：10 个内建预设 + 自订预设收进一个菜单，省掉整块芯片墙。
 * 照 [CabinetHeatmapScreen] 的范式用 TonalActionButton + DropdownMenu，
 * 避开 ExposedDropdownMenuBox 的不稳定 API。
 *
 * 自订预设的重命名/删除入口放在菜单末尾：仍是一键可达，但不会在页面里占一整块。
 */
@Composable
internal fun EqualizerPresetMenu(
    items: List<EqualizerPresetMenuItem>,
    expanded: Boolean,
    onExpandChange: (Boolean) -> Unit,
    onSelect: (AudioPreset) -> Unit,
    onRename: (AudioPreset) -> Unit,
    onDelete: (AudioPreset) -> Unit,
) {
    val current = items.firstOrNull { it.selected }
    val triggerLabel =
        if (current == null) {
            stringResource(R.string.eq_preset_custom_draft)
        } else {
            stringResource(R.string.eq_preset_menu_trigger, current.label)
        }
    val renameLabel = stringResource(R.string.eq_preset_rename)
    val deleteLabel = stringResource(R.string.eq_preset_delete)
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
            val customItems = items.filter { !it.preset.builtin }
            if (customItems.isNotEmpty()) {
                PjmDivider()
                customItems.forEach { item ->
                    DropdownMenuItem(
                        text = { Text("$renameLabel：${item.label}") },
                        onClick = {
                            onExpandChange(false)
                            onRename(item.preset)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("$deleteLabel：${item.label}") },
                        onClick = {
                            onExpandChange(false)
                            onDelete(item.preset)
                        },
                    )
                }
            }
        }
    }
}
