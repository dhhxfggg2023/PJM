package com.dhhxfggg.pjm.ui.screen

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.audio.AudioEffectScope
import com.dhhxfggg.pjm.domain.audio.AudioEqExport
import com.dhhxfggg.pjm.domain.audio.AudioEqPackageIo
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioTuningSpec
import com.dhhxfggg.pjm.domain.audio.SystemScopeStatus
import com.dhhxfggg.pjm.domain.audio.systemScopeStatus
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.domain.util.ShareUtils
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import kotlinx.coroutines.launch
import kotlin.math.abs

// 均衡器页面里的高级音效分区（低音调谐 / 限幅器 / 声道平衡）与导入/导出区。
// 与 [SettingsAudioSection.kt] 分开只为控制单文件规模；所有写入仍只经 AudioSettings。

@Composable
internal fun EqualizerTuningSection(
    state: AudioSettings.State,
    bypassing: Boolean,
) {
    val context = LocalContext.current
    val resetDone = stringResource(R.string.eq_tuning_reset_done)
    val activeCount = AudioTuningSpec.activeCount(state.bassBoostDb, state.limiterEnabled, state.balance)
    // 高级音效独立于均衡开关（只受旁路对比暂停），这里只用于状态提示文案。
    val pausedByBypass = bypassing
    SettingsCategory(title = stringResource(R.string.eq_tuning_title)) {
        Text(
            text = stringResource(R.string.eq_tuning_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        )
        // ---- 低音调谐 ----
        TuningHeading(
            title = stringResource(R.string.eq_bass_title),
            description = stringResource(R.string.eq_bass_desc),
        )
        TuningSliderRow(
            label = stringResource(R.string.eq_bass_gain_label),
            valueText =
                if (state.bassBoostDb <= 0.0) {
                    stringResource(R.string.eq_bass_off)
                } else {
                    stringResource(
                        R.string.eq_bass_at,
                        formatSignedDb(state.bassBoostDb).removePrefix("+").removeSuffix(" dB"),
                        stringResource(R.string.eq_bass_freq_value, state.bassFreqHz.toInt()),
                    )
                },
            value = state.bassBoostDb.toFloat(),
            range = 0f..AudioTuningSpec.BASS_GAIN_LIMIT_DB.toFloat(),
            onChange = { AudioSettings.setBassBoostDb(context, it.toDouble()) },
        )
        TuningSliderRow(
            label = stringResource(R.string.eq_bass_freq_label),
            valueText = stringResource(R.string.eq_bass_freq_value, state.bassFreqHz.toInt()),
            value = state.bassFreqHz.toFloat(),
            range = AudioTuningSpec.BASS_FREQ_MIN_HZ.toFloat()..AudioTuningSpec.BASS_FREQ_MAX_HZ.toFloat(),
            onChange = { AudioSettings.setBassFrequency(context, it.toDouble()) },
            enabled = state.bassBoostDb > 0.0,
        )
        // ---- 限幅器 ----
        TuningHeading(title = stringResource(R.string.eq_limiter_title), description = null)
        SettingsSwitch(
            icon = Lucide.ShieldCheck,
            title = stringResource(R.string.eq_limiter_title),
            description = stringResource(R.string.eq_limiter_desc),
            checked = state.limiterEnabled,
            onCheckedChange = { AudioSettings.setLimiterEnabled(context, it) },
            accent = PresetLavender,
        )
        TuningSliderRow(
            label = stringResource(R.string.eq_limiter_threshold_label),
            // 文案自带 dBFS 单位，这里只传带符号数字，避免出现「-3 dB dBFS」
            valueText = stringResource(R.string.eq_limiter_threshold_value, formatSignedNumber(state.limiterThresholdDb)),
            value = state.limiterThresholdDb.toFloat(),
            range = AudioTuningSpec.LIMITER_THRESHOLD_MIN_DB.toFloat()..AudioTuningSpec.LIMITER_THRESHOLD_MAX_DB.toFloat(),
            onChange = { AudioSettings.setLimiterThreshold(context, it.toDouble()) },
            enabled = state.limiterEnabled,
        )
        TuningSliderRow(
            label = stringResource(R.string.eq_limiter_release_label),
            valueText = stringResource(R.string.eq_limiter_release_value, state.limiterReleaseMs.toInt()),
            value = state.limiterReleaseMs.toFloat(),
            range = AudioTuningSpec.LIMITER_RELEASE_MIN_MS.toFloat()..AudioTuningSpec.LIMITER_RELEASE_MAX_MS.toFloat(),
            onChange = { AudioSettings.setLimiterRelease(context, it.toDouble()) },
            enabled = state.limiterEnabled,
        )
        // ---- 声道平衡 ----
        TuningHeading(
            title = stringResource(R.string.eq_balance_title),
            description = stringResource(R.string.eq_balance_desc),
        )
        TuningSliderRow(
            label = stringResource(R.string.eq_balance_label),
            valueText = balanceLabel(state.balance),
            value = state.balance.toFloat(),
            range = AudioTuningSpec.BALANCE_MIN.toFloat()..AudioTuningSpec.BALANCE_MAX.toFloat(),
            onChange = { AudioSettings.setBalance(context, it.toDouble()) },
        )
        Text(
            text =
                if (activeCount > 0) {
                    when {
                        pausedByBypass -> stringResource(R.string.eq_tuning_summary_paused, activeCount)
                        state.enabled -> stringResource(R.string.eq_tuning_summary_on, activeCount)
                        else -> stringResource(R.string.eq_tuning_summary_on_eq_off, activeCount)
                    }
                } else {
                    stringResource(R.string.eq_tuning_summary_off)
                },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        )
        TextActionButton(
            text = stringResource(R.string.eq_tuning_reset),
            icon = Lucide.RotateCcw,
            onClick = {
                AudioSettings.resetTuning(context)
                AppNoticeBus.success(title = resetDone)
            },
        )
    }
}

@Composable
private fun balanceLabel(balance: Double): String {
    val percent = (abs(balance) * 100).toInt()
    return when {
        percent == 0 -> stringResource(R.string.eq_balance_center)
        balance < 0 -> stringResource(R.string.eq_balance_left, percent)
        else -> stringResource(R.string.eq_balance_right, percent)
    }
}

@Composable
private fun TuningHeading(
    title: String,
    description: String?,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
    )
    if (description != null) {
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        )
    }
}

@Composable
private fun TuningSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    enabled: Boolean = true,
) {
    val labelColor = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = labelColor,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PjmSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            valueRange = range,
            onValueChange = onChange,
            enabled = enabled,
        )
    }
}

/**
 * 导入/导出：导出写缓存后走系统分享（与 AI 记忆包同一套路），导入走系统文档选择器。
 * 两条路径都在协程里做 IO，失败只用应用内提示（AppNoticeBus），不弹系统通知。
 */
@Composable
internal fun EqualizerPresetTransferSection(state: AudioSettings.State) {
    val context = LocalContext.current
    // 在组合期固定 Application Context：协程里取资源字符串时不能用 LocalContext（lint: LocalContextGetResourceValueCall）
    val appContext = context.applicationContext ?: context
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val shareTitle = stringResource(R.string.eq_export_share_title)
    val exportFailedTemplate = stringResource(R.string.eq_export_failed, "%s")
    val importInvalid = stringResource(R.string.eq_import_invalid)
    val importFailedTemplate = stringResource(R.string.eq_import_failed, "%s")
    val importTooLarge = stringResource(R.string.eq_import_too_large)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null || busy) return@rememberLauncherForActivityResult
            busy = true
            scope.launch {
                try {
                    val text =
                        AudioEqPackageIo.readText(appContext, uri).getOrElse {
                            val reason = it.message ?: it.javaClass.simpleName
                            AppNoticeBus.warning(title = if (reason == "TOO_LARGE") importTooLarge else importFailedTemplate.replace("%s", reason))
                            return@launch
                        }
                    val decoded = AudioEqExport.decode(text)
                    if (decoded == null) {
                        AppNoticeBus.warning(title = importInvalid)
                    } else {
                        val count = AudioSettings.importPackage(appContext, decoded)
                        AppNoticeBus.success(title = appContext.getString(R.string.eq_import_success, count))
                    }
                } finally {
                    busy = false
                }
            }
        }
    SettingsCategory(title = stringResource(R.string.eq_export_title)) {
        Text(
            text = stringResource(R.string.eq_export_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Small),
            horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextActionButton(
                text = stringResource(R.string.eq_export_action),
                icon = Lucide.Save,
                onClick = {
                    if (busy) return@TextActionButton
                    busy = true
                    scope.launch {
                        try {
                            AudioEqPackageIo.writeExportFile(context, AudioSettings.exportPackage()).fold(
                                onSuccess = { file ->
                                    val chooser = ShareUtils.createShareChooser(context, file, shareTitle, "application/json")
                                    if (chooser == null) {
                                        AppNoticeBus.warning(title = exportFailedTemplate.replace("%s", "no share target"))
                                    } else {
                                        runCatching { context.startActivity(chooser.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) }
                                            .onFailure { AppNoticeBus.warning(title = exportFailedTemplate.replace("%s", it.message ?: it.javaClass.simpleName)) }
                                    }
                                },
                                onFailure = { AppNoticeBus.warning(title = exportFailedTemplate.replace("%s", it.message ?: "IO")) },
                            )
                        } finally {
                            busy = false
                        }
                    }
                },
            )
            TextActionButton(
                text = stringResource(R.string.eq_import_action),
                icon = Lucide.FolderOpen,
                onClick = {
                    if (busy) return@TextActionButton
                    picker.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
            )
        }
    }
}

/**
 * 生效范围：仅 PJM 内（默认，自研 DSP）或所有应用（额外挂载系统 AudioEffect）。
 * 系统挂载失败时提示会自动退回；旁路对比期间临时释放系统效果，结束恢复。
 */
@Composable
internal fun EqualizerScopeSection(
    state: AudioSettings.State,
    bypassing: Boolean = false,
) {
    val context = LocalContext.current
    // state 来自 StateFlow 收集：任何设置变更都会触发重组，这里直接读取最新的挂载结果
    val attached = AudioEqRuntime.globalActive
    val status =
        systemScopeStatus(
            scope = state.scope,
            attached = attached,
            eqEnabled = state.enabled,
            bassGainDb = state.bassBoostDb,
            bypassing = bypassing,
        )
    SettingsCategory(title = stringResource(R.string.eq_scope_title)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PjmChip(
                selected = state.scope == AudioEffectScope.PJM_ONLY,
                onClick = { AudioSettings.setScope(context, AudioEffectScope.PJM_ONLY) },
                label = stringResource(R.string.eq_scope_in_app),
            )
            PjmChip(
                selected = state.scope == AudioEffectScope.ALL_APPS,
                onClick = {
                    AudioSettings.setScope(context, AudioEffectScope.ALL_APPS)
                },
                label = stringResource(R.string.eq_scope_all_apps),
            )
        }
        Text(
            text =
                if (state.scope == AudioEffectScope.ALL_APPS) {
                    stringResource(R.string.eq_scope_all_apps_desc)
                } else {
                    stringResource(R.string.eq_scope_in_app_desc)
                },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        )
        if (state.scope == AudioEffectScope.ALL_APPS) {
            Text(
                text =
                    when {
                        status == SystemScopeStatus.ATTACHED -> stringResource(R.string.eq_scope_system_on)
                        status == SystemScopeStatus.PAUSED_BY_BYPASS -> stringResource(R.string.eq_scope_system_paused_by_bypass)
                        status == SystemScopeStatus.UNSUPPORTED -> stringResource(R.string.eq_scope_system_off)
                        else -> stringResource(R.string.eq_scope_idle_note)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = if (status == SystemScopeStatus.ATTACHED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            )
        }
    }
}
