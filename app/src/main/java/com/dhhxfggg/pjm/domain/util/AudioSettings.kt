package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.content.SharedPreferences
import com.dhhxfggg.pjm.domain.audio.AudioEqExport
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioEqSnapshot
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.audio.AudioTuningSpec
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 全局音频设置的唯一所有者：10 段均衡器 + 自订预设 + 应用内音量 + 高级音效。
 *
 * ### 存储
 * 仍是 SharedPreferences（`pjm_audio`）：读取点有同步需求，且都是小值。
 * 第二版键带 `eq2_` 前缀；旧版的 `eq_enabled` / `band_0..4` / `app_volume` 在首次加载时
 * 一次性迁移，旧键原样保留不删（回退安装旧版本仍能读到用户原来的设置）。
 *
 * ### 生效路径
 * 每次写入后立刻更新 [AudioEqRuntime.snapshot]；所有正在播放的
 * [com.dhhxfggg.pjm.domain.audio.PjmEqualizerProcessor] 在下一个音频缓冲区读到新快照，
 * 无需重建播放器、不中断播放。应用内音量由各播放器读取（后台服务轮询、发现页借还时刷新、
 * 聊天语音创建时应用）。
 *
 * ### 高级音效
 * 低音调谐、限幅器、声道平衡与均衡共用同一份快照与持久化文件（v3 新增键，缺省值即不处理），
 * 旧版升级不丢配置、不需要迁移就得到安全默认值。
 */
object AudioSettings {
    private const val TAG = "AudioSettings"
    private const val FILE = "pjm_audio"

    /** 应用内音量键（沿用旧键，迁移前后都读它） */
    private const val KEY_VOLUME = "app_volume"

    /** 旧版均衡器开关（沿用，语义不变） */
    private const val KEY_ENABLED = "eq_enabled"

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

    /** 旧版 5 段 → 新版 10 段最近的频段下标：60→62、230→250、910→1k、3600→4k、14000→16k */
    private val LEGACY_BAND_MAP = intArrayOf(1, 3, 5, 7, 9)

    /** 旧版预设的展示名（迁移生成的自订预设） */
    private const val LEGACY_PRESET_NAME = "旧版 5 段"

    /** 自订预设未保存草稿的标识：此时没有任何预设被选中 */
    const val DRAFT_PRESET_ID = ""

    /** 自订预设数量上限，防止偏好文件无限增长 */
    internal const val MAX_CUSTOM_PRESETS = 40

    /** 完整设置快照（界面订阅） */
    data class State(
        val enabled: Boolean = false,
        val gainsDb: List<Double> = List(EqualizerSpec.BAND_COUNT) { 0.0 },
        val preampDb: Double = 0.0,
        val autoHeadroom: Boolean = true,
        val selectedPresetId: String = AudioPresets.FLAT_ID,
        val customPresets: List<AudioPreset> = emptyList(),
        val appVolume: Float = 1f,
        val bassBoostDb: Double = 0.0,
        val bassFreqHz: Double = AudioTuningSpec.BASS_DEFAULT_FREQ_HZ,
        val limiterEnabled: Boolean = false,
        val limiterThresholdDb: Double = AudioTuningSpec.LIMITER_THRESHOLD_DEFAULT_DB,
        val limiterReleaseMs: Double = AudioTuningSpec.LIMITER_RELEASE_DEFAULT_MS,
        val balance: Double = 0.0,
    ) {
        /** 含自动余量的实际前级（dB） */
        val effectivePreampDb: Double
            get() = EqualizerSpec.effectivePreampDb(gainsDb.toDoubleArray(), preampDb, autoHeadroom)

        /** 当前是否被用户改过（非全平或前级非零） */
        val isModified: Boolean
            get() = gainsDb.any { it != 0.0 } || preampDb != 0.0

        /** 除均衡器外是否还有任何高级音效处于非中性状态 */
        val hasTuning: Boolean
            get() =
                bassBoostDb > 0.0 ||
                    limiterEnabled ||
                    balance != 0.0
    }

    private val _state = MutableStateFlow(State())

    /** 当前设置；[init] 之前是默认值（关闭、全平） */
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var bypassed: Boolean = false

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * 进程启动时调用一次：读取配置、执行旧版迁移、发布第一份运行时快照。
     * 可重复调用（幂等）。
     */
    @Synchronized
    fun init(context: Context) {
        val p = prefs(context)
        runCatching { migrateIfNeeded(p) }.onFailure { PjmLogger.w(TAG, "迁移旧版均衡器设置失败: ${it.message}") }
        val loaded = readState(p)
        _state.value = loaded
        publish(loaded)
    }

    /** 均衡器是否启用 */
    fun isEqualizerEnabled(context: Context): Boolean = _state.value.enabled

    /** 开关均衡器并立即生效；关闭时处理器透传，不丢配置 */
    fun setEqualizerEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        update(context) { it.copy(enabled = enabled) }
    }

    /** 应用内音量，取值 0..1，不改动系统音量 */
    fun appVolume(context: Context): Float = _state.value.appVolume.coerceIn(0f, 1f)

    /** 设置应用内音量，越界值会被夹到 0..1 */
    fun setAppVolume(
        context: Context,
        volume: Float,
    ) {
        val clamped = volume.coerceIn(0f, 1f)
        prefs(context).edit().putFloat(KEY_VOLUME, clamped).apply()
        _state.value = _state.value.copy(appVolume = clamped)
    }

    /** 设置单个频段增益（dB，±12），并立即重新应用到正在播放的音频 */
    fun setBandGainDb(
        context: Context,
        index: Int,
        db: Double,
    ) {
        if (index !in 0 until EqualizerSpec.BAND_COUNT) return
        val clamped = EqualizerSpec.clampGain(db)
        update(context) { current ->
            if (current.gainsDb.getOrElse(index) { 0.0 } == clamped) {
                current
            } else {
                val next = current.gainsDb.toMutableList().also { it[index] = clamped }
                current.copy(gainsDb = next, selectedPresetId = DRAFT_PRESET_ID)
            }
        }
    }

    /** 手动前级（dB，±12）。叠加在自动余量之上。 */
    fun setPreampDb(
        context: Context,
        db: Double,
    ) {
        val clamped = EqualizerSpec.clampPreamp(db)
        update(context) { it.copy(preampDb = clamped) }
    }

    /** 自动余量开关：打开时按频段正增益总和自动压低前级，防止削波 */
    fun setAutoHeadroom(
        context: Context,
        enabled: Boolean,
    ) {
        update(context) { it.copy(autoHeadroom = enabled) }
    }

    /** 低音调谐增益（dB，0..+12）；0 表示关闭低架滤波 */
    fun setBassBoostDb(
        context: Context,
        db: Double,
    ) {
        val clamped = AudioTuningSpec.clampBassGain(db)
        update(context) { it.copy(bassBoostDb = clamped) }
    }

    /** 低音调谐的截止频率（Hz，60..200） */
    fun setBassFrequency(
        context: Context,
        hz: Double,
    ) {
        val clamped = AudioTuningSpec.clampBassFreq(hz)
        update(context) { it.copy(bassFreqHz = clamped) }
    }

    /** 限幅器开关：只压超过阈值的瞬态峰值 */
    fun setLimiterEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        update(context) { it.copy(limiterEnabled = enabled) }
    }

    /** 限幅阈值（dBFS，-24..0） */
    fun setLimiterThreshold(
        context: Context,
        db: Double,
    ) {
        val clamped = AudioTuningSpec.clampLimiterThreshold(db)
        update(context) { it.copy(limiterThresholdDb = clamped) }
    }

    /** 限幅释放时间（毫秒，20..500） */
    fun setLimiterRelease(
        context: Context,
        ms: Double,
    ) {
        val clamped = AudioTuningSpec.clampLimiterRelease(ms)
        update(context) { it.copy(limiterReleaseMs = clamped) }
    }

    /** 声道平衡（-1 全左 / 0 居中 / +1 全右） */
    fun setBalance(
        context: Context,
        balance: Double,
    ) {
        val clamped = AudioTuningSpec.clampBalance(balance)
        update(context) { it.copy(balance = clamped) }
    }

    /** 恢复高级音效为中性：低音归零、限幅关闭、平衡居中（不动均衡器与预设） */
    fun resetTuning(context: Context) {
        update(context) {
            it.copy(
                bassBoostDb = 0.0,
                bassFreqHz = AudioTuningSpec.BASS_DEFAULT_FREQ_HZ,
                limiterEnabled = false,
                limiterThresholdDb = AudioTuningSpec.LIMITER_THRESHOLD_DEFAULT_DB,
                limiterReleaseMs = AudioTuningSpec.LIMITER_RELEASE_DEFAULT_MS,
                balance = 0.0,
            )
        }
    }

    /** 套用一个预设（内建或自订），立即生效。自订预设不存在时忽略。 */
    fun selectPreset(
        context: Context,
        preset: AudioPreset,
    ) {
        val resolved = AudioPresets.find(preset.id, _state.value.customPresets) ?: return
        update(context) { it.copy(gainsDb = resolved.normalizedGains().toList(), selectedPresetId = resolved.id) }
    }

    /**
     * 保存当前增益为自订预设：同名自订预设已存在时覆盖它的曲线，否则新建。
     * 保存后该预设成为当前选中项。名称不合法（空）时返回 null。
     */
    fun saveCustomPreset(
        context: Context,
        rawName: String,
        gainsDb: List<Double> = _state.value.gainsDb,
    ): AudioPreset? {
        val name = AudioPresets.sanitizeName(rawName) ?: return null
        val current = _state.value
        val normalized = List(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(gainsDb.getOrElse(i) { 0.0 }) }
        val existing = current.customPresets.firstOrNull { it.name.equals(name, ignoreCase = true) }
        val saved =
            if (existing != null) {
                existing.copy(name = name, gainsDb = normalized)
            } else {
                if (current.customPresets.size >= MAX_CUSTOM_PRESETS) return null
                AudioPreset(id = AudioPreset.CUSTOM_PREFIX + UUID.randomUUID().toString().take(8), name = name, gainsDb = normalized, builtin = false)
            }
        val customs = if (existing != null) current.customPresets.map { if (it.id == saved.id) saved else it } else current.customPresets + saved
        update(context) { it.copy(gainsDb = normalized, customPresets = customs, selectedPresetId = saved.id) }
        return saved
    }

    /** 重命名自订预设；空名、重名或不存在返回 false。内建预设不可改名。 */
    fun renameCustomPreset(
        context: Context,
        id: String,
        rawName: String,
    ): Boolean {
        val name = AudioPresets.sanitizeName(rawName) ?: return false
        val current = _state.value
        val target = current.customPresets.firstOrNull { it.id == id } ?: return false
        if (current.customPresets.any { it.id != id && it.name.equals(name, ignoreCase = true) }) return false
        update(context) { s -> s.copy(customPresets = s.customPresets.map { if (it.id == target.id) it.copy(name = name) else it }) }
        return true
    }

    /** 删除自订预设。若删的是当前选中项，保留当前曲线作为未保存草稿（不突然改变听感）。 */
    fun deleteCustomPreset(
        context: Context,
        id: String,
    ) {
        val current = _state.value
        if (current.customPresets.none { it.id == id }) return
        update(context) { s ->
            s.copy(
                customPresets = s.customPresets.filterNot { it.id == id },
                selectedPresetId = if (s.selectedPresetId == id) DRAFT_PRESET_ID else s.selectedPresetId,
            )
        }
    }

    /** 恢复默认：全平、手动前级归零、选中「平坦」；总开关、音量、自订预设与高级音效不动。 */
    fun resetEqualizer(context: Context) {
        update(context) {
            it.copy(gainsDb = List(EqualizerSpec.BAND_COUNT) { 0.0 }, preampDb = 0.0, selectedPresetId = AudioPresets.FLAT_ID)
        }
    }

    /** 临时旁路（A/B 对比）：只改运行时快照，不落盘；松开恢复。 */
    fun setBypass(bypass: Boolean) {
        bypassed = bypass
        publish(_state.value)
    }

    /** 导出当前声音形态为可交换包（不含应用内音量）。 */
    fun exportPackage(): AudioEqExport = AudioPackageTransfer.exportFrom(_state.value)

    /** 导入声音包：覆盖曲线与高级设置，自订预设按名称合并，应用内音量不变；返回预设条数。 */
    fun importPackage(
        context: Context,
        payload: AudioEqExport,
    ): Int = AudioPackageTransfer.importInto(context, payload)

    // ---- 内部：持久化 + 状态发布 ----

    internal fun update(
        context: Context,
        transform: (State) -> State,
    ) {
        val previous = _state.value
        val next = transform(previous)
        if (next == previous) return
        persist(prefs(context), next)
        _state.value = next
        publish(next)
    }

    private fun persist(
        p: SharedPreferences,
        state: State,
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
        editor.putInt(KEY_SCHEMA, SCHEMA_VERSION)
        editor.apply()
    }

    private fun publish(state: State) {
        AudioEqRuntime.snapshot =
            AudioEqSnapshot(
                enabled = state.enabled,
                gainsDb = state.gainsDb.toDoubleArray(),
                preampDb = state.preampDb,
                autoHeadroom = state.autoHeadroom,
                bypass = bypassed,
                bassBoostDb = state.bassBoostDb,
                bassFreqHz = state.bassFreqHz,
                limiterEnabled = state.limiterEnabled,
                limiterThresholdDb = state.limiterThresholdDb,
                limiterReleaseMs = state.limiterReleaseMs,
                balance = state.balance,
            )
    }

    private fun readState(p: SharedPreferences): State {
        val enabled = p.getBoolean(KEY_ENABLED, false)
        val gains = parseGains(p.getString(KEY_GAINS, null))
        val preamp = EqualizerSpec.clampPreamp(p.getFloat(KEY_PREAMP, 0f).toDouble())
        val autoHeadroom = p.getBoolean(KEY_AUTO_HEADROOM, true)
        val customs = decodeCustoms(p.getString(KEY_CUSTOM_PRESETS, null))
        val selected = p.getString(KEY_SELECTED_PRESET, AudioPresets.FLAT_ID) ?: AudioPresets.FLAT_ID
        val resolvedSelected = if (selected == DRAFT_PRESET_ID || AudioPresets.find(selected, customs) != null) selected else DRAFT_PRESET_ID
        val volume = p.getFloat(KEY_VOLUME, 1f).coerceIn(0f, 1f)
        return State(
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
        )
    }

    /** 旧版 5 段（60/230/910/3600/14000 Hz）迁移到新版 10 段最近频段。 */
    private fun migrateIfNeeded(p: SharedPreferences) {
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
