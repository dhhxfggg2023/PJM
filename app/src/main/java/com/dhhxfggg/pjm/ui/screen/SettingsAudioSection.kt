package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.audio.AudioStepSpec
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import com.dhhxfggg.pjm.domain.audio.builtinPresetLabelRes
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import kotlin.math.roundToInt

// 音频播放设置页：均衡器与音量都在这里，不再拆成独立的均衡器子页。
// 基础区（开关/曲线/预设/频段/音量）常显；高级区（前级/范围/高级音效/导入导出）
// 由「高级设置」按钮展开。状态只有一个所有者：AudioSettings.state（StateFlow）。
// 子组件（步进行、预设菜单、删除确认、名称映射）拆在 Equalizer*.kt。

/** 命名弹窗的两种用途 */
private sealed interface NameDialog {
    data object Save : NameDialog

    data class Rename(
        val preset: AudioPreset,
    ) : NameDialog
}

/**
 * 均衡器全部内容（不含外层滚动容器）。
 * [showAdvanced] 为 true 时连前级/范围/高级音效/导入导出一起显示；
 * 为 false 时只显示基础调节区。
 */
@Composable
private fun EqualizerBody(
    state: AudioSettings.State,
    showAdvanced: Boolean,
    bypassing: Boolean,
    onBypassChange: (Boolean) -> Unit,
    onEditBand: (Int) -> Unit,
    onManagePresets: () -> Unit,
    onSavePreset: () -> Unit,
) {
    val context = LocalContext.current
    val bandResetTitle = stringResource(R.string.eq_band_reset)
    var presetMenuExpanded by remember { mutableStateOf(false) }
    // 竖条推子默认收起：10 列推子常显时容易误触，点「调整频段」才展开。
    var showBands by remember { mutableStateOf(false) }
    val presetItems =
        equalizerPresetMenuItems(state, AudioPresets.BUILTINS.associate { it.id to stringResource(builtinPresetLabelRes(it.id)) })
    val selectedPreset = AudioPresets.find(state.selectedPresetId, state.customPresets)
    val effectivePreamp = state.effectivePreampDb

    // ---- 总开关 ----
    SettingsCategory(title = stringResource(R.string.eq_title)) {
        SettingsSwitch(
            icon = Lucide.SlidersHorizontal,
            title = stringResource(R.string.audio_eq_enabled),
            description = stringResource(R.string.audio_eq_hint),
            checked = state.enabled,
            onCheckedChange = { AudioSettings.setEqualizerEnabled(context, it) },
            accent = PresetLavender,
        )
        Text(
            text = stringResource(R.string.eq_ai_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        )
    }
    // ---- 频响曲线 + 状态 ----
    SettingsCategory(title = stringResource(R.string.eq_curve_title)) {
        EqualizerResponseCurve(
            gainsDb = state.gainsDb,
            preampDb = effectivePreamp,
            dimmed = !state.enabled || bypassing,
            contentDescription = stringResource(R.string.eq_curve_description),
            modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Small),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text =
                    when {
                        bypassing -> stringResource(R.string.eq_status_bypass)
                        !state.enabled -> stringResource(R.string.eq_status_off)
                        else -> stringResource(R.string.eq_status_on)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = if (bypassing || !state.enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.eq_preamp_readout, formatSignedDb(effectivePreamp)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    // ---- 预设：下拉切换 + 新建 + 管理 ----
    SettingsCategory(title = stringResource(R.string.eq_presets_title)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EqualizerPresetMenu(
                items = presetItems,
                expanded = presetMenuExpanded,
                onExpandChange = { presetMenuExpanded = it },
                onSelect = { AudioSettings.selectPreset(context, it) },
            )
            Text(
                text =
                    when {
                        selectedPreset == null -> stringResource(R.string.eq_preset_custom_draft)
                        selectedPreset.builtin -> stringResource(R.string.eq_preset_builtin_current)
                        else -> stringResource(R.string.eq_preset_custom_current, selectedPreset.name)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(start = PjmSpacing.Small),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextActionButton(text = stringResource(R.string.eq_preset_manage), onClick = onManagePresets)
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            horizontalArrangement = Arrangement.End,
        ) {
            TextActionButton(text = stringResource(R.string.eq_preset_save), onClick = onSavePreset)
        }
    }
    // ---- 10 段竖向混音台：默认收起，点按钮才展开，避免误触 ----
    SettingsCategory(title = stringResource(R.string.eq_bands_title)) {
        TextActionButton(
            text = stringResource(if (showBands) R.string.eq_bands_hide else R.string.eq_bands_show),
            icon = if (showBands) Lucide.ChevronUp else Lucide.SlidersHorizontal,
            onClick = { showBands = !showBands },
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        if (showBands) {
            EqualizerMixer(
                gainsDb = state.gainsDb,
                onCommit = { index, value -> AudioSettings.setBandGainDb(context, index, value) },
                onResetBand = { index ->
                    AudioSettings.setBandGainDb(context, index, 0.0)
                    AppNoticeBus.info(title = bandResetTitle)
                },
                onEditBand = onEditBand,
            )
            Text(
                text = stringResource(R.string.eq_band_hint_stepper),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            )
        }
    }
    if (showAdvanced) {
        // ---- 前级 ----
        SettingsCategory(title = stringResource(R.string.eq_preamp_title)) {
            SettingsSwitch(
                icon = Lucide.ShieldCheck,
                title = stringResource(R.string.eq_auto_headroom_title),
                description = stringResource(R.string.eq_auto_headroom_desc),
                checked = state.autoHeadroom,
                onCheckedChange = { AudioSettings.setAutoHeadroom(context, it) },
            )
            AudioStepperRow(
                label = stringResource(R.string.eq_preamp_manual_label),
                valueText = formatSignedDb(state.preampDb),
                onStep = { dir -> AudioSettings.setPreampDb(context, AudioStepSpec.preampDb(state.preampDb, dir)) },
                canDecrease = AudioStepSpec.preampDb(state.preampDb, -1) != state.preampDb,
                canIncrease = AudioStepSpec.preampDb(state.preampDb, 1) != state.preampDb,
            )
            Text(
                text = stringResource(R.string.eq_preamp_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            )
        }
        EqualizerScopeSection(state = state, bypassing = bypassing)
        EqualizerTuningSection(state = state, bypassing = bypassing)
        EqualizerPresetTransferSection(state = state)
        // ---- 底部动作：恢复默认 / A/B 旁路 ----
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextActionButton(
                text = stringResource(R.string.eq_reset),
                icon = Lucide.RotateCcw,
                onClick = { AudioSettings.resetEqualizer(context) },
            )
            PjmChip(
                selected = bypassing,
                enabled = state.enabled || state.hasTuning,
                onClick = { onBypassChange(!bypassing) },
                label = stringResource(R.string.eq_bypass),
            )
        }
    }
}

/**
 * 音频播放设置：开关/均衡器主体/音量都在这一个页面。
 * 高级项默认收起，点「高级设置」才展开；不再有独立的均衡器子页面。
 */
@Composable
internal fun AudioPlaybackSettings() {
    val context = LocalContext.current
    val state by AudioSettings.state.collectAsStateWithLifecycle()
    val savedTitleTemplate = stringResource(R.string.eq_preset_saved, "%s")
    val saveFailedTitle = stringResource(R.string.eq_preset_save_failed)
    val renameFailedTitle = stringResource(R.string.eq_preset_rename_failed)
    var showAdvanced by remember { mutableStateOf(false) }
    var nameDialog by remember { mutableStateOf<NameDialog?>(null) }
    var pendingDelete by remember { mutableStateOf<AudioPreset?>(null) }
    var bandInputIndex by remember { mutableStateOf<Int?>(null) }
    var presetManagerOpen by remember { mutableStateOf(false) }
    var bypassing by remember { mutableStateOf(false) }
    val selectedPreset = AudioPresets.find(state.selectedPresetId, state.customPresets)

    val bypassUsable = state.enabled || state.hasTuning
    DisposableEffect(Unit) { onDispose { AudioSettings.setBypass(false) } }
    LaunchedEffect(bypassUsable) {
        if (!bypassUsable && bypassing) {
            bypassing = false
            AudioSettings.setBypass(false)
        }
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_volume)) {
            AudioStepperRow(
                label = stringResource(R.string.audio_app_volume),
                valueText = "${(state.appVolume * 100).roundToInt()}%",
                onStep = { dir -> AudioSettings.setAppVolume(context, AudioStepSpec.volume(state.appVolume, dir)) },
                canDecrease = AudioStepSpec.volume(state.appVolume, -1) != state.appVolume,
                canIncrease = AudioStepSpec.volume(state.appVolume, 1) != state.appVolume,
            )
        }
        EqualizerBody(
            state = state,
            showAdvanced = showAdvanced,
            bypassing = bypassing,
            onBypassChange = { next ->
                bypassing = next
                AudioSettings.setBypass(next)
            },
            onEditBand = { bandInputIndex = it },
            onManagePresets = { presetManagerOpen = true },
            onSavePreset = { nameDialog = NameDialog.Save },
        )
        // ---- 高级设置展开入口 ----
        TextActionButton(
            text = stringResource(if (showAdvanced) R.string.eq_advanced_hide else R.string.eq_advanced_show),
            icon = if (showAdvanced) Lucide.ChevronUp else Lucide.ChevronDown,
            onClick = { showAdvanced = !showAdvanced },
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        SettingsBottomSpacer()
    }

    // ---- 弹窗：保存 / 重命名 / 删除确认 / 预设管理 / 精确输入 ----
    nameDialog?.let { dialog ->
        when (dialog) {
            is NameDialog.Save ->
                EqualizerPresetNameDialog(
                    title = stringResource(R.string.eq_preset_save),
                    hint = stringResource(R.string.eq_preset_save_hint),
                    initialName = selectedPreset?.takeIf { !it.builtin }?.name.orEmpty(),
                    onConfirm = { name ->
                        val saved = AudioSettings.saveCustomPreset(context, name)
                        nameDialog = null
                        if (saved == null) {
                            AppNoticeBus.warning(title = saveFailedTitle)
                        } else {
                            AppNoticeBus.success(title = savedTitleTemplate.replace("%s", saved.name))
                        }
                    },
                    onDismiss = { nameDialog = null },
                )
            is NameDialog.Rename ->
                EqualizerPresetNameDialog(
                    title = stringResource(R.string.eq_preset_rename),
                    hint = stringResource(R.string.eq_preset_rename_hint),
                    initialName = dialog.preset.name,
                    onConfirm = { name ->
                        val ok = AudioSettings.renameCustomPreset(context, dialog.preset.id, name)
                        nameDialog = null
                        if (!ok) AppNoticeBus.warning(title = renameFailedTitle)
                    },
                    onDismiss = { nameDialog = null },
                )
        }
    }
    pendingDelete?.let { preset ->
        PjmConfirmDeletePresetDialog(
            preset = preset,
            onConfirm = {
                AudioSettings.deleteCustomPreset(context, preset.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
    if (presetManagerOpen) {
        EqualizerPresetManagerDialog(
            customPresets = state.customPresets,
            selectedPresetId = state.selectedPresetId,
            onSelect = { AudioSettings.selectPreset(context, it) },
            onRename = { nameDialog = NameDialog.Rename(it) },
            onDelete = { pendingDelete = it },
            onDismiss = { presetManagerOpen = false },
        )
    }
    bandInputIndex?.let { index ->
        EqualizerBandInputDialog(
            label = EqualizerSpec.label(index),
            current = state.gainsDb[index],
            onConfirm = { value ->
                AudioSettings.setBandGainDb(context, index, value.toDouble())
                bandInputIndex = null
            },
            onDismiss = { bandInputIndex = null },
        )
    }
}

/**
 * 均衡器独立页的兼容入口。
 * 导航路由 SettingsPage.Equalizer 是外部契约，保留此函数避免契约断裂；
 * 内容已合并进 [AudioPlaybackSettings]，复用同一页面，高级项默认收起。
 */
@Composable
internal fun EqualizerPage() {
    AudioPlaybackSettings()
}
