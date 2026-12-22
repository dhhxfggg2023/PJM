package com.dhhxfggg.pjm.domain.audio

import kotlin.math.round
import kotlin.math.roundToInt

/**
 * 音频参数的步进规格：均衡器与高级音效的 − / + 每点一次改多少。
 *
 * 界面不再用可拖动的横向滑条（点一下就会跳到手指位置，很容易误触），
 * 改为逐格步进。步长、范围全部收在这里，界面与测试读同一份；
 * 上下限直接复用 [EqualizerSpec] 与 [AudioTuningSpec]，不另写一套数字。
 */
object AudioStepSpec {
    /** 单个频段每格 1 dB */
    const val BAND_DB = 1.0

    /** 手动前级每格 1 dB */
    const val PREAMP_DB = 1.0

    /** 低音增益每格 1 dB */
    const val BASS_GAIN_DB = 1.0

    /** 低音截止频率每格 5 Hz */
    const val BASS_FREQ_HZ = 5.0

    /** 限幅阈值每格 1 dB */
    const val LIMITER_THRESHOLD_DB = 1.0

    /** 限幅释放时间每格 10 ms */
    const val LIMITER_RELEASE_MS = 10.0

    /** 声道平衡每格 5% */
    const val BALANCE = 0.05

    /** 应用内音量每格 5% */
    const val VOLUME = 0.05

    /**
     * 把 [value] 对齐到 [step] 网格后沿 [direction]（+1 增大 / -1 减小）移动一格，
     * 再夹到 [min]..[max]。
     *
     * 结果保留三位小数：0.05 这类步长在二进制浮点里加几次就会带出 0.15000000000000002 的尾巴，
     * 不修掉的话读数与持久化都会变脏。非有限值（NaN/Infinity）按中性值 0 处理，不把脏数据带进设置。
     */
    fun step(
        value: Double,
        step: Double,
        direction: Int,
        min: Double,
        max: Double,
    ): Double {
        if (!value.isFinite()) return 0.0
        if (step <= 0.0 || direction == 0) return value.coerceIn(min, max)
        val index = (value / step).roundToInt() + direction
        val snapped = round(index * step * 1000.0) / 1000.0
        val clamped = snapped.coerceIn(min, max)
        return if (clamped == 0.0) 0.0 else clamped
    }

    fun bandGainDb(
        current: Double,
        direction: Int,
    ): Double = step(current, BAND_DB, direction, -EqualizerSpec.GAIN_LIMIT_DB, EqualizerSpec.GAIN_LIMIT_DB)

    fun preampDb(
        current: Double,
        direction: Int,
    ): Double = step(current, PREAMP_DB, direction, -EqualizerSpec.PREAMP_LIMIT_DB, EqualizerSpec.PREAMP_LIMIT_DB)

    fun bassGainDb(
        current: Double,
        direction: Int,
    ): Double = step(current, BASS_GAIN_DB, direction, 0.0, AudioTuningSpec.BASS_GAIN_LIMIT_DB)

    fun bassFreqHz(
        current: Double,
        direction: Int,
    ): Double = step(current, BASS_FREQ_HZ, direction, AudioTuningSpec.BASS_FREQ_MIN_HZ, AudioTuningSpec.BASS_FREQ_MAX_HZ)

    fun limiterThresholdDb(
        current: Double,
        direction: Int,
    ): Double = step(current, LIMITER_THRESHOLD_DB, direction, AudioTuningSpec.LIMITER_THRESHOLD_MIN_DB, AudioTuningSpec.LIMITER_THRESHOLD_MAX_DB)

    fun limiterReleaseMs(
        current: Double,
        direction: Int,
    ): Double = step(current, LIMITER_RELEASE_MS, direction, AudioTuningSpec.LIMITER_RELEASE_MIN_MS, AudioTuningSpec.LIMITER_RELEASE_MAX_MS)

    fun balance(
        current: Double,
        direction: Int,
    ): Double = step(current, BALANCE, direction, AudioTuningSpec.BALANCE_MIN, AudioTuningSpec.BALANCE_MAX)

    fun volume(
        current: Float,
        direction: Int,
    ): Float = step(current.toDouble(), VOLUME, direction, 0.0, 1.0).toFloat()
}
