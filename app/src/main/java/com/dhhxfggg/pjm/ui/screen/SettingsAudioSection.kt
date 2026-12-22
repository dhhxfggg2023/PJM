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

// 音频播放设置页与它的均衡器页。
//
// 设置状态只有一个所有者：AudioSettings.state（StateFlow）。本文件只订阅并转发操作，
// 不持有任何副本 —— 摘要、曲线、推子、预设列表读到的永远是同一份值。
// 均衡器挂在每个播放器自己的 AudioProcessor 上，不再依赖系统 session 0。
// 子组件（步进行、预设菜单、删除确认、名称映射）拆在 Equalizer*.kt。
// 竖推子不设独立 nestedScroll 消费：拖动开始会暂时禁用整页 verticalScroll，
// 否则同方向手势会被外层页面抢走（这是旧版竖推子失败的根因）。

/**
 * 均衡器页：总开关、实时频响曲线、预设下拉菜单、10 段步进行、前级与自动余量。
 *
 * 所有写入立即生效（播放中同样即时），不需要「保存」按钮；只有命名自定义预设才弹窗。
 * 旁路对比（A/B）只是页面内的临时状态：不改开关、不落盘、离开页面自动解除。
 *
 * 10 段频段改成竖向混音台；前级与高级参数沿用 −/+ 步进，避免横滑条点按即跳值的误触。
 */
@Composable
internal fun EqualizerPage() {
    val context = LocalContext.current
    val state by AudioSettings.state.collectAsStateWithLifecycle()
    // 弹窗回调不是组合作用域：先在组合期取好文案，回调里只做纯数据操作
    val savedTitleTemplate = stringResource(R.string.eq_preset_saved, "%s")
    val saveFailedTitle = stringResource(R.string.eq_preset_save_failed)
    val renameFailedTitle = stringResource(R.string.eq_preset_rename_failed)
    val bandResetTitle = stringResource(R.string.eq_band_reset)
    var nameDialog by remember { mutableStateOf<NameDialog?>(null) }
    var pendingDelete by remember { mutableStateOf<AudioPreset?>(null) }
    var presetMenuExpanded by remember { mutableStateOf(false) }
    var presetManagerOpen by remember { mutableStateOf(false) }
    var bandInputIndex by remember { mutableStateOf<Int?>(null) }
    var bypassing by remember { mutableStateOf(false) }
    val presetItems =
        equalizerPresetMenuItems(state, AudioPresets.BUILTINS.associate { it.id to stringResource(builtinPresetLabelRes(it.id)) })
    val selectedPreset = AudioPresets.find(state.selectedPresetId, state.customPresets)
    val effectivePreamp = state.effectivePreampDb

    // 离开页面自动解除旁路，避免临时状态残留到其他播放场景。
    // 高级音效独立于均衡总开关：只要还有任一项可能生效（均衡开启或存在高级音效），旁路对比就可用；
    // 只有当均衡与所有高级音效都处于中性时，才自动解除旁路。
    val bypassUsable = state.enabled || state.hasTuning
    DisposableEffect(Unit) { onDispose { AudioSettings.setBypass(false) } }
    LaunchedEffect(bypassUsable) {
        if (!bypassUsable && bypassing) {
            bypassing = false
            AudioSettings.setBypass(false)
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
    ) {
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
        // ---- 预设：下拉菜单（内建 + 自订），省掉一整块芯片墙 ----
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
                TextActionButton(
                    text = stringResource(R.string.eq_preset_manage),
                    onClick = { presetManagerOpen = true },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
                horizontalArrangement = Arrangement.End,
            ) {
                TextActionButton(
                    text = stringResource(R.string.eq_preset_save),
                    onClick = { nameDialog = NameDialog.Save },
                )
            }
        }
        // ---- 10 段步进行 ----
        SettingsCategory(title = stringResource(R.string.eq_bands_title)) {
            EqualizerMixer(
                gainsDb = state.gainsDb,
                onCommit = { index, value -> AudioSettings.setBandGainDb(context, index, value) },
                onResetBand = { index ->
                    AudioSettings.setBandGainDb(context, index, 0.0)
                    AppNoticeBus.info(title = bandResetTitle)
                },
                onEditBand = { bandInputIndex = it },
            )
            Text(
                text = stringResource(R.string.eq_band_hint_stepper),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            )
        }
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
                enabled = bypassUsable,
                onClick = {
                    val next = !bypassing
                    bypassing = next
                    AudioSettings.setBypass(next)
                },
                label = stringResource(R.string.eq_bypass),
            )
        }
        SettingsBottomSpacer()
    }

    // ---- 弹窗：保存 / 重命名 / 删除确认 ----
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

/** 命名弹窗的两种用途 */
private sealed interface NameDialog {
    data object Save : NameDialog

    data class Rename(
        val preset: AudioPreset,
    ) : NameDialog
}

/**
 * 音频播放设置：均衡器摘要、应用内音量。
 * 两者都全局生效（PJM 内所有播放器共享），后台播放同样走这套配置。
 *
 * @param onOpenEqualizer 打开均衡器页（三级页面，返回回到本页）
 */
@Composable
internal fun AudioPlaybackSettings(onOpenEqualizer: () -> Unit) {
    val context = LocalContext.current
    val state by AudioSettings.state.collectAsStateWithLifecycle()
    val selected = AudioPresets.find(state.selectedPresetId, state.customPresets)
    val presetName =
        when {
            selected == null -> stringResource(R.string.eq_preset_custom_draft)
            selected.builtin -> stringResource(builtinPresetLabelRes(selected.id))
            else -> selected.name
        }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_audio)) {
            SettingsSwitch(
                icon = Lucide.SlidersHorizontal,
                title = stringResource(R.string.audio_eq_enabled),
                description = stringResource(R.string.audio_eq_hint),
                checked = state.enabled,
                onCheckedChange = { AudioSettings.setEqualizerEnabled(context, it) },
                accent = PresetLavender,
            )
            // 摘要：当前预设 + 实际前级 + 调整入口。数据直接来自 AudioSettings.state，
            // 与均衡器页读同一份值，调完返回不会显示旧值。
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.eq_summary_preset, presetName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.eq_summary_preamp, formatSignedDb(state.effectivePreampDb)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextActionButton(text = stringResource(R.string.eq_adjust), onClick = onOpenEqualizer)
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_volume)) {
            AudioStepperRow(
                label = stringResource(R.string.audio_app_volume),
                valueText = "${(state.appVolume * 100).roundToInt()}%",
                onStep = { dir -> AudioSettings.setAppVolume(context, AudioStepSpec.volume(state.appVolume, dir)) },
                canDecrease = AudioStepSpec.volume(state.appVolume, -1) != state.appVolume,
                canIncrease = AudioStepSpec.volume(state.appVolume, 1) != state.appVolume,
            )
        }
        SettingsBottomSpacer()
    }
}
