package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.domain.audio.AudioEqExport
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.audio.AudioTuningSpec
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import java.util.UUID

/**
 * 音效设置包的导入/导出逻辑（从 [AudioSettings] 拆出，避免状态所有者膨胀）。
 *
 * 导出只带「声音形态」：当前曲线、手动前级、自动余量、自订预设与高级音效；
 * 不包含应用内音量。导入覆盖曲线与高级设置，自订预设按名称合并（同名覆盖其曲线，
 * 其余保留），受 [AudioSettings.MAX_CUSTOM_PRESETS] 上限约束。
 */
internal object AudioPackageTransfer {
    fun exportFrom(state: AudioSettings.State): AudioEqExport =
        AudioEqExport(
            enableEq = state.enabled,
            gainsDb = state.gainsDb,
            preampDb = state.preampDb,
            autoHeadroom = state.autoHeadroom,
            presets = state.customPresets.map { AudioEqExport.NamedCurve(it.name, it.gainsDb) },
            bassBoostDb = state.bassBoostDb,
            bassFreqHz = state.bassFreqHz,
            limiterEnabled = state.limiterEnabled,
            limiterThresholdDb = state.limiterThresholdDb,
            limiterReleaseMs = state.limiterReleaseMs,
            balance = state.balance,
        )

    fun importInto(
        context: Context,
        payload: AudioEqExport,
    ): Int {
        val normalized = List(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(payload.gainsDb.getOrElse(i) { 0.0 }) }
        var written = 0
        AudioSettings.update(context) { current ->
            written = 0
            val merged = mergePresets(current.customPresets, payload.presets, onWritten = { written++ })
            current.copy(
                enabled = payload.enableEq,
                gainsDb = normalized,
                preampDb = EqualizerSpec.clampPreamp(payload.preampDb),
                autoHeadroom = payload.autoHeadroom,
                customPresets = merged,
                selectedPresetId = resolveSelected(normalized, merged),
                bassBoostDb = AudioTuningSpec.clampBassGain(payload.bassBoostDb),
                bassFreqHz = AudioTuningSpec.clampBassFreq(payload.bassFreqHz),
                limiterEnabled = payload.limiterEnabled,
                limiterThresholdDb = AudioTuningSpec.clampLimiterThreshold(payload.limiterThresholdDb),
                limiterReleaseMs = AudioTuningSpec.clampLimiterRelease(payload.limiterReleaseMs),
                balance = AudioTuningSpec.clampBalance(payload.balance),
            )
        }
        return written
    }

    private fun mergePresets(
        existing: List<AudioPreset>,
        incoming: List<AudioEqExport.NamedCurve>,
        onWritten: () -> Unit,
    ): List<AudioPreset> {
        val result = existing.toMutableList()
        for (curve in incoming) {
            val name = AudioPresets.sanitizeName(curve.name) ?: continue
            val gains = List(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(curve.gainsDb.getOrElse(i) { 0.0 }) }
            val hit = result.indexOfFirst { it.name.equals(name, ignoreCase = true) }
            if (hit >= 0) {
                result[hit] = result[hit].copy(name = name, gainsDb = gains)
                onWritten()
            } else if (result.size < AudioSettings.MAX_CUSTOM_PRESETS) {
                result += AudioPreset(id = AudioPreset.CUSTOM_PREFIX + UUID.randomUUID().toString().take(8), name = name, gainsDb = gains, builtin = false)
                onWritten()
            }
        }
        return result
    }

    /** 导入后选中态：曲线正好是某个内建/自订预设则选中它，否则保留为未保存草稿。 */
    private fun resolveSelected(
        gains: List<Double>,
        customs: List<AudioPreset>,
    ): String {
        AudioPresets.BUILTINS.firstOrNull { it.gainsDb == gains }?.let { return it.id }
        customs.firstOrNull { it.gainsDb == gains }?.let { return it.id }
        return AudioSettings.DRAFT_PRESET_ID
    }
}
