package com.dhhxfggg.pjm.domain.util

import android.content.SharedPreferences
import com.dhhxfggg.pjm.domain.audio.AudioEffectScope
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.audio.AudioTuningSpec
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * 音频设置的 SharedPreferences 读写与迁移（从 [AudioSettings] 拆出的持久化协作者）。
 *
 * 键仍沿用 pjm_audio / eq2_*：对外格式不变，只是代码归属变了。
 * 旧版 5 段设置（schema < 2）迁移为 `custom_legacy5` 预设，旧键保留不删。
 */
internal object AudioSettingsStore {
    const val TAG = "AudioSettingsStore"
    private const val FILE = "pjm_audio"

    /** 应用内音量键（沿用旧键，迁移前后都读它） */
    private const val KEY_VOLUME = "app_volume"

    /** 旧版均衡器开关（沿用，语义不变） */
    private const val KEY_ENABLED = "eq_enabled"

    /** 打开设置偏好文件 */
    fun prefs(context: android.content.Context): SharedPreferences = (context.applicationContext ?: context).getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)

    /** 只持久化均衡开关（音量和它同文件，由这里统一写，避免两处各写一个键） */
    fun writeEnabled(
        context: android.content.Context,
        enabled: Boolean,
    ) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** 只持久化应用内音量 */
    fun writeVolume(
        context: android.content.Context,
        volume: Float,
    ) {
        prefs(context).edit().putFloat(KEY_VOLUME, volume).apply()
    }

    private const val KEY_SCHEMA = "eq2_schema"
    private const val SCHEMA_VERSION = 3
    private const val KEY_GAINS = "eq2_gains"
    private const val KEY_PREAMP = "eq2_preamp"
    private const val KEY_AUTO_HEADROOM = "eq2_auto_headroom"
    private const val KEY_SELECTED_PRESET = "eq2_selected_preset"
    private const val KEY_CUSTOM_PRESETS = "eq2_custom_presets"
    private const val KEY_BASS_GAIN = "eq2_bass_gain"
    private const val KEY_BASS_FREQ = "eq2_bass_freq"
    private const val KEY_LIMITER_ENABLED = "eq2_limiter_enabled"
    private const val KEY_LIMITER_THRESHOLD = "eq2_limiter_threshold"
    private const val KEY_LIMITER_RELEASE = "eq2_limiter_release"
    private const val KEY_BALANCE = "eq2_balance"
    private const val KEY_SCOPE = "eq2_scope"

    /** 旧版 5 段 → 新版 10 段最近的频段下标：60→62、230→250、910→1k、3600→4k、14000→16k */
    private val LEGACY_BAND_MAP = intArrayOf(1, 3, 5, 7, 9)

    /** 旧版预设的展示名（迁移生成的自订预设） */
    private const val LEGACY_PRESET_NAME = "旧版 5 段"

    /** 自订预设未保存草稿的标识：此时没有任何预设被选中 */
    const val DRAFT_PRESET_ID = ""

    /** 自订预设数量上限，防止偏好文件无限增长 */
    const val MAX_CUSTOM_PRESETS = 40

    fun persist(
        p: SharedPreferences,
        state: AudioSettings.State,
    ) {
        val editor = p.edit()
        editor.putBoolean(KEY_ENABLED, state.enabled)
        editor.putString(KEY_GAINS, state.gainsDb.joinToString(",") { trimNumber(it) })
        editor.putFloat(KEY_PREAMP, state.preampDb.toFloat())
        editor.putBoolean(KEY_AUTO_HEADROOM, state.autoHeadroom)
        editor.putString(KEY_SELECTED_PRESET, state.selectedPresetId)
        editor.putString(KEY_CUSTOM_PRESETS, encodeCustoms(state.customPresets))
        editor.putFloat(KEY_BASS_GAIN, state.bassBoostDb.toFloat())
        editor.putFloat(KEY_BASS_FREQ, state.bassFreqHz.toFloat())
        editor.putBoolean(KEY_LIMITER_ENABLED, state.limiterEnabled)
        editor.putFloat(KEY_LIMITER_THRESHOLD, state.limiterThresholdDb.toFloat())
        editor.putFloat(KEY_LIMITER_RELEASE, state.limiterReleaseMs.toFloat())
        editor.putFloat(KEY_BALANCE, state.balance.toFloat())
        editor.putString(KEY_SCOPE, state.scope.name)
        editor.putInt(KEY_SCHEMA, SCHEMA_VERSION)
        editor.apply()
    }

    fun readState(p: SharedPreferences): AudioSettings.State {
        val enabled = p.getBoolean(KEY_ENABLED, false)
        val gains = parseGains(p.getString(KEY_GAINS, null))
        val preamp = EqualizerSpec.clampPreamp(p.getFloat(KEY_PREAMP, 0f).toDouble())
        val autoHeadroom = p.getBoolean(KEY_AUTO_HEADROOM, true)
        val customs = decodeCustoms(p.getString(KEY_CUSTOM_PRESETS, null))
        val selected = p.getString(KEY_SELECTED_PRESET, AudioPresets.FLAT_ID) ?: AudioPresets.FLAT_ID
        val resolvedSelected = if (selected == DRAFT_PRESET_ID || AudioPresets.find(selected, customs) != null) selected else DRAFT_PRESET_ID
        val volume = p.getFloat(KEY_VOLUME, 1f).coerceIn(0f, 1f)
        return AudioSettings.State(
            enabled = enabled,
            gainsDb = gains,
            preampDb = preamp,
            autoHeadroom = autoHeadroom,
            selectedPresetId = resolvedSelected,
            customPresets = customs,
            appVolume = volume,
            bassBoostDb = AudioTuningSpec.clampBassGain(p.getFloat(KEY_BASS_GAIN, 0f).toDouble()),
            bassFreqHz = AudioTuningSpec.clampBassFreq(p.getFloat(KEY_BASS_FREQ, AudioTuningSpec.BASS_DEFAULT_FREQ_HZ.toFloat()).toDouble()),
            limiterEnabled = p.getBoolean(KEY_LIMITER_ENABLED, false),
            limiterThresholdDb = AudioTuningSpec.clampLimiterThreshold(p.getFloat(KEY_LIMITER_THRESHOLD, AudioTuningSpec.LIMITER_THRESHOLD_DEFAULT_DB.toFloat()).toDouble()),
            limiterReleaseMs = AudioTuningSpec.clampLimiterRelease(p.getFloat(KEY_LIMITER_RELEASE, AudioTuningSpec.LIMITER_RELEASE_DEFAULT_MS.toFloat()).toDouble()),
            balance = AudioTuningSpec.clampBalance(p.getFloat(KEY_BALANCE, 0f).toDouble()),
            scope = parseScope(p.getString(KEY_SCOPE, null)),
        )
    }

    private fun parseScope(raw: String?): AudioEffectScope = AudioEffectScope.entries.firstOrNull { it.name == raw } ?: AudioEffectScope.PJM_ONLY

    /** 旧版 5 段（60/230/910/3600/14000 Hz）迁移到新版 10 段最近频段。 */

    fun migrateIfNeeded(p: SharedPreferences) {
        if (p.getInt(KEY_SCHEMA, 0) >= SCHEMA_VERSION) return
        val mapped = DoubleArray(EqualizerSpec.BAND_COUNT)
        var hasLegacyData = false
        val legacy = DoubleArray(LEGACY_BAND_MAP.size)
        for (i in legacy.indices) {
            val key = "band_$i"
            if (p.contains(key)) {
                hasLegacyData = true
                legacy[i] = runCatching { p.getFloat(key, 0f).toDouble() }.getOrDefault(0.0).coerceIn(-12.0, 12.0)
            }
        }
        for (i in legacy.indices) mapped[LEGACY_BAND_MAP[i]] = EqualizerSpec.clampGain(legacy[i])
        var customs = decodeCustoms(p.getString(KEY_CUSTOM_PRESETS, null))
        var selected = p.getString(KEY_SELECTED_PRESET, AudioPresets.FLAT_ID) ?: AudioPresets.FLAT_ID
        if (hasLegacyData && mapped.any { it != 0.0 }) {
            val legacyPreset =
                AudioPreset(
                    id = AudioPreset.CUSTOM_PREFIX + "legacy5",
                    name = LEGACY_PRESET_NAME,
                    gainsDb = mapped.toList(),
                    builtin = false,
                )
            customs = customs.filterNot { it.id == legacyPreset.id } + legacyPreset
            selected = legacyPreset.id
        }
        val editor = p.edit()
        if (p.getInt(KEY_SCHEMA, 0) < 2) {
            editor.putString(KEY_GAINS, mapped.joinToString(",") { trimNumber(it) })
            editor.putFloat(KEY_PREAMP, 0f)
            editor.putBoolean(KEY_AUTO_HEADROOM, true)
            editor.putString(KEY_SELECTED_PRESET, selected)
            editor.putString(KEY_CUSTOM_PRESETS, encodeCustoms(customs))
        }
        editor.putInt(KEY_SCHEMA, SCHEMA_VERSION)
        editor.commit()
    }

    private fun parseGains(raw: String?): List<Double> {
        val values = raw?.split(",")?.mapNotNull { it.trim().toDoubleOrNull() } ?: emptyList()
        return List(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(values.getOrElse(i) { 0.0 }) }
    }

    private fun encodeCustoms(presets: List<AudioPreset>): String {
        val array = JSONArray()
        presets.forEach { preset ->
            array.put(
                JSONObject()
                    .put("id", preset.id)
                    .put("name", preset.name)
                    .put("gains", JSONArray(preset.normalizedGains().map { trimNumber(it) })),
            )
        }
        return array.toString()
    }

    private fun decodeCustoms(raw: String?): List<AudioPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "")
                    val name = obj.optString("name", "")
                    if (!id.startsWith(AudioPreset.CUSTOM_PREFIX) || name.isBlank()) continue
                    val gainsArray = obj.optJSONArray("gains") ?: continue
                    val gains = List(EqualizerSpec.BAND_COUNT) { index -> EqualizerSpec.clampGain(gainsArray.optDouble(index, 0.0)) }
                    add(AudioPreset(id = id, name = name, gainsDb = gains, builtin = false))
                }
            }
        }.getOrDefault(emptyList())
    }

    /** 去掉浮点尾巴（12.0000001 → 12.0），让偏好文件里的数值稳定、可读 */
    private fun trimNumber(value: Double): String {
        val rounded = Math.round(value * 100.0) / 100.0
        return if (rounded == Math.floor(rounded) && !rounded.isInfinite()) rounded.toLong().toString() + ".0" else rounded.toString()
    }
}
