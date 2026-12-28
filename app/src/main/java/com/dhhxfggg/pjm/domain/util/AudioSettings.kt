package com.dhhxfggg.pjm.domain.util

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.dhhxfggg.pjm.domain.audio.AudioEffectScope
import com.dhhxfggg.pjm.domain.audio.AudioEqExport
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioEqSnapshot
import com.dhhxfggg.pjm.domain.audio.AudioPreset
import com.dhhxfggg.pjm.domain.audio.AudioPresets
import com.dhhxfggg.pjm.domain.audio.AudioSystemFx
import com.dhhxfggg.pjm.domain.audio.AudioTuningSpec
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import com.dhhxfggg.pjm.domain.audio.systemChainWanted
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
internal fun cacheableApplicationContext(context: Context): Context? = context.applicationContext

object AudioSettings {
    private const val TAG = "AudioSettings"

    /** 自订预设未保存草稿的标识（与持久化层共用同一份值） */
    const val DRAFT_PRESET_ID = AudioSettingsStore.DRAFT_PRESET_ID

    /** 自订预设数量上限 */
    const val MAX_CUSTOM_PRESETS = AudioSettingsStore.MAX_CUSTOM_PRESETS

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
        val scope: AudioEffectScope = AudioEffectScope.PJM_ONLY,
    ) {
        /** 含自动余量的实际前级（dB） */
        val effectivePreampDb: Double
            get() = EqualizerSpec.effectivePreampDb(gainsDb.toDoubleArray(), preampDb, autoHeadroom)

        /** 当前是否被用户改过（非全平或前级非零） */
        val isModified: Boolean
            get() = gainsDb.any { it != 0.0 } || preampDb != 0.0

        /** 除均衡器外是否还有任何高级音效处于非中性状态（判定口径见 AudioTuningSpec.activeCount） */
        val hasTuning: Boolean
            get() = AudioTuningSpec.hasActiveTuning(bassBoostDb, limiterEnabled, balance)
    }

    private val _state = MutableStateFlow(State())

    /** 当前设置；[init] 之前是默认值（关闭、全平） */
    val state: StateFlow<State> = _state.asStateFlow()

    /**
     * 应用内音量的实时流。播放器订阅它即可在设置变更的同一帧改音量，
     * 不必再轮询或等播放器借出/重建。
     */
    val appVolumeFlow: Flow<Float> get() = _state.map { it.appVolume }.distinctUntilChanged()

    @Volatile
    private var bypassed: Boolean = false

    private fun prefs(context: Context): SharedPreferences {
        val app = cacheableApplicationContext(context)
        lastContext = app as? Application
        return AudioSettingsStore.prefs(app ?: context)
    }

    /**
     * 进程启动时调用一次：读取配置、执行旧版迁移、发布第一份运行时快照。
     * 可重复调用（幂等）。
     */
    @Synchronized
    fun init(context: Context) {
        val p = prefs(context)
        runCatching { AudioSettingsStore.migrateIfNeeded(p) }.onFailure { PjmLogger.w(TAG, "迁移旧版均衡器设置失败: ${it.message}") }
        val loaded = AudioSettingsStore.readState(p)
        _state.value = loaded
        publish(loaded)
        applySystemFx(context, loaded)
    }

    /** 均衡器是否启用 */
    fun isEqualizerEnabled(context: Context): Boolean = _state.value.enabled

    /** 开关均衡器并立即生效；关闭时处理器透传，不丢配置 */
    fun setEqualizerEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        AudioSettingsStore.writeEnabled(context, enabled)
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
        AudioSettingsStore.writeVolume(context, clamped)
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

    /**
     * 一次写入整条 10 段曲线（AI 音频能力用）：长度不足补 0、越界值夹到 ±12 dB，
     * 写入后成为未保存的自定义草稿（与逐段拖动同一口径）。
     */
    fun setGainsDb(
        context: Context,
        gainsDb: List<Double>,
    ) {
        val normalized = List(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(gainsDb.getOrElse(i) { 0.0 }) }
        update(context) { current ->
            if (current.gainsDb == normalized) {
                current
            } else {
                current.copy(gainsDb = normalized, selectedPresetId = DRAFT_PRESET_ID)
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

    /**
     * 临时旁路（A/B 对比）：只改运行时快照，不落盘；松开恢复。
     * 系统全局范围下同时暂停系统效果链，避免旁路只关掉了 PJM 内处理而全局还在处理。
     */
    @Synchronized
    fun setBypass(bypass: Boolean) {
        bypassed = bypass
        val state = _state.value
        if (state.scope == AudioEffectScope.ALL_APPS && bypass) {
            // 旁路进入时立刻释放系统链；恢复由 lastContext 重新挂载
            AudioEqRuntime.globalActive = false
            AudioSystemFx.release()
        }
        publish(state)
        if (state.scope == AudioEffectScope.ALL_APPS && !bypass) {
            lastContext?.let { applySystemFx(it, state) }
        }
    }

    /** 最近一次绑定到的 Application Context：供旁路恢复时重新挂载系统链（不持有 Activity） */
    @Volatile
    @SuppressLint("StaticFieldLeak") // 只赋 cacheableApplicationContext 的 Application，绝不存 Activity
    private var lastContext: Application? = null

    /** 导出当前声音形态为可交换包（不含应用内音量）。 */
    fun exportPackage(): AudioEqExport = AudioPackageTransfer.exportFrom(_state.value)

    /** 导入声音包：覆盖曲线与高级设置，自订预设按名称合并，应用内音量不变；返回实际写入（新增或覆盖）的自订预设条数。 */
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
        AudioSettingsStore.persist(prefs(context), next)
        _state.value = next
        publish(next)
        applySystemFx(context, next)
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
                scope = state.scope,
            )
    }

    /** 生效范围：PJM 内自研 DSP（默认）或额外挂载系统全局音效链（均衡 + 低音） */
    fun setScope(
        context: Context,
        scope: AudioEffectScope,
    ) {
        update(context) { it.copy(scope = scope) }
    }

    /**
     * 把当前设置应用到系统音效链（仅 ALL_APPS 范围），并记录是否真正挂载成功。
     * 失败设备自动退回：范围偏好保留（下次启用或重启时重试），PJM 内处理器继续正常处理，
     * 绝不静音；系统挂载成功时 PJM 内处理器跳过均衡与低音，避免双重处理。
     */
    private fun applySystemFx(
        context: Context,
        state: State,
    ) {
        if (state.scope != AudioEffectScope.ALL_APPS) {
            AudioSystemFx.release()
            AudioEqRuntime.globalActive = false
            return
        }
        // 均衡与低音各自独立：均衡关但低音调谐仍开时，系统链仍需挂载低音增强（只禁用均衡段）
        // 「是否需要系统链」的判定与界面状态文案共用 systemChainWanted，避免两处口径漂移
        val wanted = systemChainWanted(state.enabled, state.bassBoostDb, bypassed)
        val eqWanted = wanted && state.enabled
        val bassWanted = wanted && state.bassBoostDb > 0.0
        if (!eqWanted && !bassWanted) {
            AudioSystemFx.release()
            AudioEqRuntime.globalActive = false
            return
        }
        val attached =
            AudioSystemFx.apply(
                eqEnabled = eqWanted,
                gainsDb = state.gainsDb.toDoubleArray(),
                preampDb = state.preampDb,
                autoHeadroom = state.autoHeadroom,
                bassBoostDb = if (bassWanted) state.bassBoostDb else 0.0,
            )
        AudioEqRuntime.globalActive = attached
    }
}
