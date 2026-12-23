package com.dhhxfggg.pjm.ui.screen

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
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
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.audio.AudioEffectScope
import com.dhhxfggg.pjm.domain.audio.AudioEqExport
import com.dhhxfggg.pjm.domain.audio.AudioEqIoException
import com.dhhxfggg.pjm.domain.audio.AudioEqIoFailure
import com.dhhxfggg.pjm.domain.audio.AudioEqPackageIo
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioStepSpec
import com.dhhxfggg.pjm.domain.audio.AudioTuningSpec
import com.dhhxfggg.pjm.domain.audio.SystemScopeStatus
import com.dhhxfggg.pjm.domain.audio.systemScopeStatus
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.domain.util.ShareUtils
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// 均衡器页面里的高级音效分区（低音调谐 / 限幅器 / 声道平衡）与导入/导出区。
// 与 [SettingsAudioSection.kt] 分开只为控制单文件规模；所有写入仍只经 AudioSettings。
// 高级参数全部改为 −/+ 步进，避免横向滑条点按即改值的误触。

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
        AudioStepperRow(
            label = stringResource(R.string.eq_bass_gain_label),
            valueText =
                if (state.bassBoostDb <= 0.0) {
                    stringResource(R.string.eq_bass_off)
                } else {
                    stringResource(
                        R.string.eq_bass_at,
                        formatSignedDb(state.bassBoostDb),
                    )
                },
            onStep = { dir -> AudioSettings.setBassBoostDb(context, AudioStepSpec.bassGainDb(state.bassBoostDb, dir)) },
            canDecrease = AudioStepSpec.bassGainDb(state.bassBoostDb, -1) != state.bassBoostDb,
            canIncrease = AudioStepSpec.bassGainDb(state.bassBoostDb, 1) != state.bassBoostDb,
        )
        AudioStepperRow(
            label = stringResource(R.string.eq_bass_freq_label),
            valueText = stringResource(R.string.eq_bass_freq_hz_value, state.bassFreqHz.roundToInt()),
            onStep = { dir -> AudioSettings.setBassFrequency(context, AudioStepSpec.bassFreqHz(state.bassFreqHz, dir)) },
            canDecrease = AudioStepSpec.bassFreqHz(state.bassFreqHz, -1) != state.bassFreqHz,
            canIncrease = AudioStepSpec.bassFreqHz(state.bassFreqHz, 1) != state.bassFreqHz,
            enabled = state.bassBoostDb > 0.0,
            labelEnabled = state.bassBoostDb > 0.0,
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
        AudioStepperRow(
            label = stringResource(R.string.eq_limiter_threshold_label),
            // 文案自带 dBFS 单位，这里只传带符号数字，避免出现「-3 dB dBFS」
            valueText = stringResource(R.string.eq_limiter_threshold_value, formatSignedNumber(state.limiterThresholdDb)),
            valueTextMinWidth = PjmSpacing.IconBox + PjmSpacing.Small,
            onStep = { dir -> AudioSettings.setLimiterThreshold(context, AudioStepSpec.limiterThresholdDb(state.limiterThresholdDb, dir)) },
            canDecrease = AudioStepSpec.limiterThresholdDb(state.limiterThresholdDb, -1) != state.limiterThresholdDb,
            canIncrease = AudioStepSpec.limiterThresholdDb(state.limiterThresholdDb, 1) != state.limiterThresholdDb,
            enabled = state.limiterEnabled,
            labelEnabled = state.limiterEnabled,
        )
        AudioStepperRow(
            label = stringResource(R.string.eq_limiter_release_label),
            valueText = stringResource(R.string.eq_limiter_release_value, state.limiterReleaseMs.roundToInt()),
            valueTextMinWidth = PjmSpacing.IconBox + PjmSpacing.Small,
            onStep = { dir -> AudioSettings.setLimiterRelease(context, AudioStepSpec.limiterReleaseMs(state.limiterReleaseMs, dir)) },
            canDecrease = AudioStepSpec.limiterReleaseMs(state.limiterReleaseMs, -1) != state.limiterReleaseMs,
            canIncrease = AudioStepSpec.limiterReleaseMs(state.limiterReleaseMs, 1) != state.limiterReleaseMs,
            enabled = state.limiterEnabled,
            labelEnabled = state.limiterEnabled,
        )
        // ---- 声道平衡 ----
        TuningHeading(
            title = stringResource(R.string.eq_balance_title),
            description = stringResource(R.string.eq_balance_desc),
        )
        AudioStepperRow(
            label = stringResource(R.string.eq_balance_label),
            valueText = balanceLabel(state.balance),
            valueTextMinWidth = PjmSpacing.IconBox + PjmSpacing.Small,
            onStep = { dir -> AudioSettings.setBalance(context, AudioStepSpec.balance(state.balance, dir)) },
            canDecrease = AudioStepSpec.balance(state.balance, -1) != state.balance,
            canIncrease = AudioStepSpec.balance(state.balance, 1) != state.balance,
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
    val percent = (abs(balance) * 100).roundToInt()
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

/** 音效包失败提示的本地化模板 id（纯数据：组合期统一由 [eqIoFailureTemplates] 取成 [EqIoFailureTemplates]）。 */
internal data class EqIoFailureResources(
    @StringRes val exportFailed: Int,
    @StringRes val importFailed: Int,
    @StringRes val tooLarge: Int,
    @StringRes val createDir: Int,
    @StringRes val writeFile: Int,
    @StringRes val readFailed: Int,
    @StringRes val unknownReason: Int,
    @StringRes val unknownWithDetail: Int,
    @StringRes val noShareTarget: Int,
)

/** 组合期按当前语言解析好的音效包失败文案模板（协程回调里不持有 LocalContext）。 */
internal data class EqIoFailureTemplates(
    val exportFailed: String,
    val importFailed: String,
    val tooLarge: String,
    val createDir: String,
    val writeFile: String,
    val readFailed: String,
    val unknownReason: String,
    val unknownWithDetail: String,
    val noShareTarget: String,
)

/** 唯一的一份资源绑定；Compose 侧用 [eqIoFailureTemplates] 解析，测试可直接拿 [EqIoFailureResources] 核对资源键。 */
internal val EQ_IO_FAILURE_RESOURCES =
    EqIoFailureResources(
        exportFailed = R.string.eq_export_failed,
        importFailed = R.string.eq_import_failed,
        tooLarge = R.string.eq_import_too_large,
        createDir = R.string.eq_io_export_dir_failed,
        writeFile = R.string.eq_io_export_write_failed,
        readFailed = R.string.eq_io_read_failed,
        unknownReason = R.string.eq_io_unknown_reason,
        unknownWithDetail = R.string.eq_io_unknown_with_detail,
        noShareTarget = R.string.eq_export_no_share_target,
    )

/** 按当前语言解析全部模板；每个模板先以 `%s` 占位取出原文，再由纯函数代入原因。 */
@Composable
internal fun eqIoFailureTemplates(): EqIoFailureTemplates {
    val res = EQ_IO_FAILURE_RESOURCES
    return EqIoFailureTemplates(
        exportFailed = stringResource(res.exportFailed, "%s"),
        importFailed = stringResource(res.importFailed, "%s"),
        tooLarge = stringResource(res.tooLarge),
        createDir = stringResource(res.createDir),
        writeFile = stringResource(res.writeFile),
        readFailed = stringResource(res.readFailed),
        unknownReason = stringResource(res.unknownReason),
        unknownWithDetail = stringResource(res.unknownWithDetail, "%s"),
        noShareTarget = stringResource(res.noShareTarget),
    )
}

/** 非 Compose 环境（测试/回调）按传入 Context 的语言解析同一份模板。 */
internal fun eqIoFailureTemplates(context: Context): EqIoFailureTemplates {
    val res = EQ_IO_FAILURE_RESOURCES
    return EqIoFailureTemplates(
        exportFailed = context.getString(res.exportFailed, "%s"),
        importFailed = context.getString(res.importFailed, "%s"),
        tooLarge = context.getString(res.tooLarge),
        createDir = context.getString(res.createDir),
        writeFile = context.getString(res.writeFile),
        readFailed = context.getString(res.readFailed),
        unknownReason = context.getString(res.unknownReason),
        unknownWithDetail = context.getString(res.unknownWithDetail, "%s"),
        noShareTarget = context.getString(res.noShareTarget),
    )
}

/** 导出失败提示：导出只可能产生建目录/写文件/未知三类原因，其余类型按未知兜底。 */
internal fun exportFailureTitle(
    failure: AudioEqIoFailure,
    templates: EqIoFailureTemplates,
): String =
    templates.exportFailed.replace(
        "%s",
        when (failure) {
            AudioEqIoFailure.CreateDir -> templates.createDir
            AudioEqIoFailure.WriteFile -> templates.writeFile
            is AudioEqIoFailure.Unknown -> unknownReasonWithDetail(templates, failure.detail)
            AudioEqIoFailure.TooLarge, AudioEqIoFailure.ReadFailed -> templates.unknownReason
        },
    )

/** 导入失败提示：文件过大仍走专用文案，其余类型映射到具体原因或未知原因（附技术细节）。 */
internal fun importFailureTitle(
    failure: AudioEqIoFailure,
    templates: EqIoFailureTemplates,
): String =
    when (failure) {
        AudioEqIoFailure.TooLarge -> templates.tooLarge
        AudioEqIoFailure.ReadFailed -> templates.importFailed.replace("%s", templates.readFailed)
        is AudioEqIoFailure.Unknown -> templates.importFailed.replace("%s", unknownReasonWithDetail(templates, failure.detail))
        // 读取路径不会产生创建目录/写入文件失败；万一复用则按未知原因提示，不冒充具体原因
        AudioEqIoFailure.CreateDir, AudioEqIoFailure.WriteFile -> templates.importFailed.replace("%s", templates.unknownReason)
    }

private fun unknownReasonWithDetail(
    templates: EqIoFailureTemplates,
    detail: String?,
): String = if (detail.isNullOrBlank()) templates.unknownReason else templates.unknownWithDetail.replace("%s", detail)

/** 把 `Result` 异常位收敛为类型化失败；非 [AudioEqIoException] 只保留技术细节。 */
internal fun audioEqIoFailureOf(error: Throwable): AudioEqIoFailure = (error as? AudioEqIoException)?.failure ?: AudioEqIoFailure.Unknown(error.message ?: error.javaClass.simpleName)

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
    val importInvalid = stringResource(R.string.eq_import_invalid)
    val ioText = eqIoFailureTemplates()
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null || busy) return@rememberLauncherForActivityResult
            busy = true
            scope.launch {
                try {
                    val text =
                        AudioEqPackageIo.readText(appContext, uri).getOrElse {
                            AppNoticeBus.warning(title = importFailureTitle(audioEqIoFailureOf(it), ioText))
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
                                        AppNoticeBus.warning(title = ioText.exportFailed.replace("%s", ioText.noShareTarget))
                                    } else {
                                        runCatching { context.startActivity(chooser.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) }
                                            .onFailure { AppNoticeBus.warning(title = ioText.exportFailed.replace("%s", it.message ?: it.javaClass.simpleName)) }
                                    }
                                },
                                onFailure = { AppNoticeBus.warning(title = exportFailureTitle(audioEqIoFailureOf(it), ioText)) },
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
