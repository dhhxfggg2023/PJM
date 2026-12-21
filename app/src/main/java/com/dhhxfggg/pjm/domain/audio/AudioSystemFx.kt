package com.dhhxfggg.pjm.domain.audio

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import com.dhhxfggg.pjm.domain.util.PjmLogger

/**
 * 跨应用的系统音效链（AudioEffect，挂在 audio session 0 的媒体输出上）。
 *
 * 只负责把「音效设置」映射到设备厂商提供的系统效果器：
 * - 系统均衡器：对设备的每个硬件频段，按它自己的中心频率采样我们 10 段曲线 + 前级的响应，
 *   再写入该频段的 level（毫贝尔）。因此曲线显示与系统实际响应一致，不受厂商频段布局影响。
 * - 系统低音增强（BassBoost）：把低音调谐增益映射为 0..1000 的强度。
 *
 * 限制（如实记录）：系统没有可移植的限幅器与声道平衡接口，这两项只在 PJM 内生效；
 * 设备创建失败（模拟器、部分厂商 ROM 或效果被占用）时 [isAttached] 为 false，
 * 调用方应退回 PJM 内自研 DSP，绝不静默无声。
 */
object AudioSystemFx {
    private const val TAG = "AudioSystemFx"

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null

    /** 当前系统链是否已成功挂载并生效 */
    @Volatile
    var isAttached: Boolean = false
        private set

    /**
     * 应用参数到系统效果链；[enabled] 为 false 时释放所有效果。
     * 返回是否已挂载（enabled 为 false 时返回 false）。
     */
    @Synchronized
    fun apply(
        eqEnabled: Boolean,
        gainsDb: DoubleArray,
        preampDb: Double,
        autoHeadroom: Boolean,
        bassBoostDb: Double,
    ): Boolean {
        val bass = clampStrength(bassBoostDb)
        if (!eqEnabled && bass == 0) {
            release()
            return false
        }
        return runCatching {
            if (eqEnabled) {
                // 硬件均衡器能表达的范围有限：把合成的 10 段曲线（含前级）逐频段写入
                val eq = equalizer ?: Equalizer(0, 0).also { equalizer = it }
                eq.enabled = true
                val levels = eq.bandLevelRange
                val minLevel = levels[0].toInt().coerceAtMost(levels[1].toInt())
                val maxLevel = levels[1].toInt().coerceAtLeast(levels[0].toInt())
                val effectivePreamp = EqualizerSpec.effectivePreampDb(gainsDb, preampDb, autoHeadroom)
                val bandCount = eq.numberOfBands.toInt().coerceAtLeast(0)
                for (band in 0 until bandCount) {
                    val range = eq.getBandFreqRange(band.toShort())
                    val centerHz = if (range != null && range.size >= 2) (range[0].toLong() + range[1]) / 2000.0 else 0.0
                    val targetDb =
                        if (centerHz > 0.0) {
                            EqualizerSpec.responseDb(gainsDb, effectivePreamp, centerHz, SYSTEM_REFERENCE_RATE)
                        } else {
                            effectivePreamp
                        }
                    // Equalizer 的 band level 单位是毫贝尔（1/100 dB）
                    val millibels = (targetDb * 100.0).toInt().coerceIn(minLevel, maxLevel)
                    runCatching { eq.setBandLevel(band.toShort(), millibels.toShort()) }
                }
            } else {
                equalizer?.let { runCatching { it.enabled = false } }
            }
            if (bass > 0) {
                val bb = bassBoost ?: BassBoost(0, 0).also { bassBoost = it }
                bb.enabled = true
                bb.setStrength(bass.toShort())
            } else {
                bassBoost?.let { runCatching { it.enabled = false } }
            }
            isAttached = true
            true
        }.getOrElse { e ->
            PjmLogger.w(TAG, "挂载系统音效失败，退回应用内处理: ${e.message}")
            release()
            false
        }
    }

    /** 释放系统效果器；切换回 PJM 内范围或退出时调用。 */
    @Synchronized
    fun release() {
        equalizer?.let {
            runCatching {
                it.enabled = false
                it.release()
            }
        }
        bassBoost?.let {
            runCatching {
                it.enabled = false
                it.release()
            }
        }
        equalizer = null
        bassBoost = null
        isAttached = false
    }

    /** 低音调谐增益（0..+12 dB）→ BassBoost 强度 0..1000 */
    fun clampStrength(bassBoostDb: Double): Int {
        if (bassBoostDb <= 0.0 || bassBoostDb.isNaN()) return 0
        return ((bassBoostDb / AudioTuningSpec.BASS_GAIN_LIMIT_DB) * 1000.0).toInt().coerceIn(0, 1000)
    }

    private const val SYSTEM_REFERENCE_RATE = 48000.0
}
