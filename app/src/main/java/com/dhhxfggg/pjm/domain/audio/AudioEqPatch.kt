package com.dhhxfggg.pjm.domain.audio

import com.dhhxfggg.pjm.domain.util.AudioSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs

/**
 * AI 音频能力一次调用里的一个原子修改。
 *
 * 解析与执行分开：解析只做校验、不碰状态；执行逐条转给 [AudioSettings] 的对应 setter。
 * 任何参数不合法时整批拒绝，不会只改一半。
 */
internal sealed interface AudioEqOp {
    data class SetEnabled(
        val value: Boolean,
    ) : AudioEqOp

    data class ApplyPreset(
        val preset: AudioPreset,
    ) : AudioEqOp

    data class SetGains(
        val gains: List<Double>,
    ) : AudioEqOp

    data class SetPreamp(
        val value: Double,
    ) : AudioEqOp

    data class SetAutoHeadroom(
        val value: Boolean,
    ) : AudioEqOp

    data class SetBassGain(
        val value: Double,
    ) : AudioEqOp

    data class SetBassFreq(
        val value: Double,
    ) : AudioEqOp

    data class SetLimiterEnabled(
        val value: Boolean,
    ) : AudioEqOp

    data class SetLimiterThreshold(
        val value: Double,
    ) : AudioEqOp

    data class SetLimiterRelease(
        val value: Double,
    ) : AudioEqOp

    data class SetBalance(
        val value: Double,
    ) : AudioEqOp

    data class SetScope(
        val value: AudioEffectScope,
    ) : AudioEqOp

    data object ResetEqualizer : AudioEqOp

    data object ResetTuning : AudioEqOp
}

/** 解析结果：要么是一组可执行的修改，要么是一条给模型看的中文原因。 */
internal sealed interface AudioEqParseResult {
    data class Ok(
        val ops: List<AudioEqOp>,
    ) : AudioEqParseResult

    data class Invalid(
        val message: String,
    ) : AudioEqParseResult
}

/** 把 `run_app_action` 的 arguments 解析并校验为 [AudioEqOp] 列表；纯函数，方便单测。 */
internal object AudioEqPatchParser {
    val ALLOWED_KEYS =
        listOf(
            "enabled",
            "preset",
            "gainsDb",
            "preampDb",
            "autoHeadroom",
            "bassBoostDb",
            "bassFreqHz",
            "limiterEnabled",
            "limiterThresholdDb",
            "limiterReleaseMs",
            "balance",
            "scope",
            "reset",
        )

    fun parse(
        args: Map<String, JsonElement>,
        state: AudioSettings.State,
    ): AudioEqParseResult {
        if (args.isEmpty()) {
            return AudioEqParseResult.Invalid("至少提供一个要修改的参数；只读当前状态请用 get_app_action。")
        }
        val unknown = args.keys.filter { it !in ALLOWED_KEYS }
        if (unknown.isNotEmpty()) {
            return AudioEqParseResult.Invalid("不支持的参数：${unknown.joinToString("、")}。可用参数：${ALLOWED_KEYS.joinToString("、")}")
        }
        args["reset"]?.let { raw ->
            if (args.size > 1) return AudioEqParseResult.Invalid("reset 不能和其他参数同时使用")
            return when (stringOf(raw)?.trim()?.lowercase()) {
                "equalizer" -> AudioEqParseResult.Ok(listOf(AudioEqOp.ResetEqualizer))
                "tuning" -> AudioEqParseResult.Ok(listOf(AudioEqOp.ResetTuning))
                else -> AudioEqParseResult.Invalid("reset 只能是 equalizer 或 tuning")
            }
        }
        if (args.containsKey("preset") && args.containsKey("gainsDb")) {
            return AudioEqParseResult.Invalid("preset 与 gainsDb 不能同时提供：套用预设或直接给 10 段曲线，二选一")
        }
        val ops = mutableListOf<AudioEqOp>()
        args["enabled"]?.let { raw ->
            val value = boolOf(raw) ?: return AudioEqParseResult.Invalid("enabled 必须是 true 或 false")
            ops += AudioEqOp.SetEnabled(value)
        }
        args["preset"]?.let { raw ->
            val name = stringOf(raw)?.trim().orEmpty()
            if (name.isEmpty()) return AudioEqParseResult.Invalid("preset 必须是非空字符串：内建预设 id（如 builtin_rock）或自订预设 id/名称")
            val preset = resolvePreset(name, state) ?: return AudioEqParseResult.Invalid("找不到预设「$name」。可用预设：${availablePresets(state)}")
            ops += AudioEqOp.ApplyPreset(preset)
        }
        args["gainsDb"]?.let { raw ->
            val gains = parseGains(raw)
            when (gains) {
                is GainParse.Ok -> ops += AudioEqOp.SetGains(gains.values)
                is GainParse.Invalid -> return AudioEqParseResult.Invalid(gains.message)
            }
        }
        var error: String? = null

        fun number(
            key: String,
            min: Double,
            max: Double,
        ): Double? {
            val raw = args[key] ?: return null
            val value = doubleOf(raw)
            if (value == null) {
                if (error == null) error = "$key 必须是数字"
                return null
            }
            if (value < min || value > max) {
                if (error == null) error = "$key = $value 超出范围 $min..$max"
                return null
            }
            return value
        }
        number("preampDb", -EqualizerSpec.PREAMP_LIMIT_DB, EqualizerSpec.PREAMP_LIMIT_DB)?.let { ops += AudioEqOp.SetPreamp(it) }
        args["autoHeadroom"]?.let { raw ->
            val value = boolOf(raw) ?: return AudioEqParseResult.Invalid("autoHeadroom 必须是 true 或 false")
            ops += AudioEqOp.SetAutoHeadroom(value)
        }
        number("bassBoostDb", 0.0, AudioTuningSpec.BASS_GAIN_LIMIT_DB)?.let { ops += AudioEqOp.SetBassGain(it) }
        number("bassFreqHz", AudioTuningSpec.BASS_FREQ_MIN_HZ, AudioTuningSpec.BASS_FREQ_MAX_HZ)?.let { ops += AudioEqOp.SetBassFreq(it) }
        args["limiterEnabled"]?.let { raw ->
            val value = boolOf(raw) ?: return AudioEqParseResult.Invalid("limiterEnabled 必须是 true 或 false")
            ops += AudioEqOp.SetLimiterEnabled(value)
        }
        number("limiterThresholdDb", AudioTuningSpec.LIMITER_THRESHOLD_MIN_DB, AudioTuningSpec.LIMITER_THRESHOLD_MAX_DB)?.let { ops += AudioEqOp.SetLimiterThreshold(it) }
        number("limiterReleaseMs", AudioTuningSpec.LIMITER_RELEASE_MIN_MS, AudioTuningSpec.LIMITER_RELEASE_MAX_MS)?.let { ops += AudioEqOp.SetLimiterRelease(it) }
        number("balance", AudioTuningSpec.BALANCE_MIN, AudioTuningSpec.BALANCE_MAX)?.let { ops += AudioEqOp.SetBalance(it) }
        error?.let { return AudioEqParseResult.Invalid(it) }
        args["scope"]?.let { raw ->
            val name = stringOf(raw)?.trim()?.uppercase() ?: return AudioEqParseResult.Invalid("scope 必须是 PJM_ONLY 或 ALL_APPS")
            val scope = AudioEffectScope.entries.firstOrNull { it.name == name } ?: return AudioEqParseResult.Invalid("scope 必须是 PJM_ONLY 或 ALL_APPS")
            ops += AudioEqOp.SetScope(scope)
        }
        if (ops.isEmpty()) return AudioEqParseResult.Invalid("没有可执行的修改：请至少提供一个有效参数")
        return AudioEqParseResult.Ok(ops)
    }

    private sealed interface GainParse {
        data class Ok(
            val values: List<Double>,
        ) : GainParse

        data class Invalid(
            val message: String,
        ) : GainParse
    }

    private fun parseGains(raw: JsonElement): GainParse {
        val array = raw as? JsonArray ?: return GainParse.Invalid("gainsDb 必须是长度 ${EqualizerSpec.BAND_COUNT} 的数字数组")
        if (array.size != EqualizerSpec.BAND_COUNT) {
            return GainParse.Invalid("gainsDb 必须正好 ${EqualizerSpec.BAND_COUNT} 个数字（从低频到高频），实际 ${array.size} 个")
        }
        val gains = array.map { doubleOf(it) ?: return GainParse.Invalid("gainsDb 的每一项都必须是数字") }
        val outOfRange = gains.indexOfFirst { abs(it) > EqualizerSpec.GAIN_LIMIT_DB }
        if (outOfRange >= 0) {
            return GainParse.Invalid("gainsDb[$outOfRange] = ${gains[outOfRange]} 超出 ±${EqualizerSpec.GAIN_LIMIT_DB.toInt()} dB 范围")
        }
        return GainParse.Ok(gains)
    }

    /** 按 id 精确匹配，或按自订预设名称（忽略大小写）匹配。 */
    private fun resolvePreset(
        name: String,
        state: AudioSettings.State,
    ): AudioPreset? = AudioPresets.find(name, state.customPresets) ?: state.customPresets.firstOrNull { it.name.equals(name, ignoreCase = true) }

    private fun availablePresets(state: AudioSettings.State): String {
        val builtin = AudioPresets.BUILTINS.joinToString("、") { it.id }
        val custom = state.customPresets.joinToString("、") { "${it.id}（${it.name}）" }.ifEmpty { "无" }
        return "内建：$builtin；自订：$custom"
    }
}

private fun boolOf(element: JsonElement): Boolean? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.content.toBooleanStrictOrNull()
}

private fun doubleOf(element: JsonElement): Double? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val value = primitive.content.toDoubleOrNull() ?: return null
    return value.takeIf { it.isFinite() }
}

private fun stringOf(element: JsonElement): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
