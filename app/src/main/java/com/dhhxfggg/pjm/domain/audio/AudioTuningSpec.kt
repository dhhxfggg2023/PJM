package com.dhhxfggg.pjm.domain.audio

import kotlin.math.abs

/**
 * 均衡器之外的高级音效参数与合法范围。
 *
 * 保持纯函数、不依赖 Android，界面、持久化与音频处理器都从这里取同一套边界：
 * - 低音调谐（Bass Tuner）：低架滤波器，把低频整体抬升，截止频率可调；
 * - 限幅器（Limiter）：瞬时峰值限幅 + 可调释放时间，只压峰、不提升整体响度；
 * - 声道平衡（Balance）：-1 全左、0 居中、+1 全右。
 */
object AudioTuningSpec {
    /** 低音增益上限（dB） */
    const val BASS_GAIN_LIMIT_DB = 12.0

    /** 低架滤波器的截止频率范围（Hz） */
    const val BASS_FREQ_MIN_HZ = 60.0
    const val BASS_FREQ_MAX_HZ = 200.0
    const val BASS_DEFAULT_FREQ_HZ = 100.0

    /** 低架滤波器 Q（平缓过渡） */
    const val BASS_Q = 0.70710678

    /** 限幅阈值（dBFS）：0 dB 表示不压，负值越大压缩越明显 */
    const val LIMITER_THRESHOLD_MIN_DB = -24.0
    const val LIMITER_THRESHOLD_MAX_DB = 0.0
    const val LIMITER_THRESHOLD_DEFAULT_DB = -1.0

    /** 限幅器释放时间（毫秒） */
    const val LIMITER_RELEASE_MIN_MS = 20.0
    const val LIMITER_RELEASE_MAX_MS = 500.0
    const val LIMITER_RELEASE_DEFAULT_MS = 100.0

    /** 声道平衡范围：-1 全左 / 0 居中 / +1 全右 */
    const val BALANCE_MIN = -1.0
    const val BALANCE_MAX = 1.0

    fun clampBassGain(db: Double): Double = if (db.isNaN()) 0.0 else db.coerceIn(0.0, BASS_GAIN_LIMIT_DB)

    fun clampBassFreq(hz: Double): Double = if (hz.isNaN()) BASS_DEFAULT_FREQ_HZ else hz.coerceIn(BASS_FREQ_MIN_HZ, BASS_FREQ_MAX_HZ)

    fun clampLimiterThreshold(db: Double): Double = if (db.isNaN()) LIMITER_THRESHOLD_DEFAULT_DB else db.coerceIn(LIMITER_THRESHOLD_MIN_DB, LIMITER_THRESHOLD_MAX_DB)

    fun clampLimiterRelease(ms: Double): Double = if (ms.isNaN()) LIMITER_RELEASE_DEFAULT_MS else ms.coerceIn(LIMITER_RELEASE_MIN_MS, LIMITER_RELEASE_MAX_MS)

    fun clampBalance(balance: Double): Double = if (balance.isNaN()) 0.0 else balance.coerceIn(BALANCE_MIN, BALANCE_MAX)

    /** 释放系数：每采样包络向 1 衰减的比例，越小释放越快 */
    fun releaseCoefficient(
        releaseMs: Double,
        sampleRate: Int,
    ): Double {
        val seconds = clampLimiterRelease(releaseMs) / 1000.0
        if (sampleRate <= 0 || seconds <= 0.0) return 0.0
        return kotlin.math.exp(-1.0 / (seconds * sampleRate))
    }

    /** 低架滤波器在当前采样率下是否可实现 */
    fun canBuildLowShelf(
        gainDb: Double,
        freqHz: Double,
        sampleRate: Double,
    ): Boolean = abs(gainDb) >= 0.01 && freqHz > 0.0 && sampleRate > 0.0 && freqHz < sampleRate * 0.49

    /**
     * 有多少项高级音效处于非中性状态（低音增益 > 0、限幅开启、声道偏离居中）。
     * 这是「高级音效是否激活」的唯一判定口径：快照透传判断、设置状态与界面读数都调用它。
     */
    fun activeCount(
        bassBoostDb: Double,
        limiterEnabled: Boolean,
        balance: Double,
    ): Int {
        var count = 0
        if (bassBoostDb > 0.0) count++
        if (limiterEnabled) count++
        if (abs(balance) > 1.0e-9) count++
        return count
    }

    /** 是否存在任何非中性的高级音效 */
    fun hasActiveTuning(
        bassBoostDb: Double,
        limiterEnabled: Boolean,
        balance: Double,
    ): Boolean = activeCount(bassBoostDb, limiterEnabled, balance) > 0
}
