package com.dhhxfggg.pjm.domain.audio

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * 10 段图形均衡器的频率与带宽定义。
 *
 * 频段取 ISO 标称的倍频程中心频率（31.25 Hz … 16 kHz），等比分布；
 * 每段用 Q ≈ 1.41 的峰值滤波器，相邻频段在几何中点处交叠。
 */
object EqualizerSpec {
    val BANDS_HZ = doubleArrayOf(31.25, 62.5, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    val LABELS = arrayOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    val BAND_COUNT: Int get() = BANDS_HZ.size

    /** 单段增益上下限（dB） */
    const val GAIN_LIMIT_DB = 12.0

    /** 前级手动增益上下限（dB） */
    const val PREAMP_LIMIT_DB = 12.0

    /** 每段滤波器的品质因数：约 1.41 对应一个倍频程的带宽 */
    const val Q = 1.41

    /** 自动余量在最大提升之上额外留的安全垫（dB），抵消段间叠加与瞬态过冲 */
    const val AUTO_HEADROOM_DB = 0.5

    /** 频率曲线横轴范围（Hz） */
    const val MIN_PLOT_HZ = 20.0
    const val MAX_PLOT_HZ = 20000.0

    /** 把用户输入夹到合法范围；NaN 按 0 处理（不把脏数据带进滤波器） */
    fun clampGain(db: Double): Double = if (db.isNaN()) 0.0 else db.coerceIn(-GAIN_LIMIT_DB, GAIN_LIMIT_DB)

    fun clampPreamp(db: Double): Double = if (db.isNaN()) 0.0 else db.coerceIn(-PREAMP_LIMIT_DB, PREAMP_LIMIT_DB)

    /** 频段显示名，如 31 Hz / 1 kHz / 16 kHz */
    fun label(index: Int): String {
        val hz = BANDS_HZ[index]
        return when {
            hz >= 1000.0 -> {
                val k = hz / 1000.0
                if (abs(k - Math.round(k)) < 0.001) "${Math.round(k)} kHz" else "%.1f kHz".format(k)
            }
            else -> "${Math.round(hz)} Hz"
        }
    }

    /** 一组频段增益的简写标签（不带单位，供紧凑读数使用），如 62 → 62 Hz */
    fun shortLabel(index: Int): String = LABELS[index]

    /** 频率在对数轴上的归一化位置 0..1，供频响曲线与交互共用。 */
    fun logPosition(freqHz: Double): Double {
        val clamped = freqHz.coerceIn(MIN_PLOT_HZ, MAX_PLOT_HZ)
        return ln(clamped / MIN_PLOT_HZ) / ln(MAX_PLOT_HZ / MIN_PLOT_HZ)
    }

    /** 对数位置反算频率，用于曲线绘制与频段标记定位。 */
    fun freqAtLogPosition(position: Double): Double {
        val clamped = position.coerceIn(0.0, 1.0)
        return MIN_PLOT_HZ * (MAX_PLOT_HZ / MIN_PLOT_HZ).pow(clamped)
    }

    /**
     * 自动前级：只降不升 —— 计算所有频段合成后相对 0 dB 的最大超出量，并留出
     * [AUTO_HEADROOM_DB] 安全垫。
     *
     * 为什么不按「正增益简单相加」：相邻峰值滤波器在彼此中心处仍有贡献，简单相加会过度
     * 压低音量（例如单段 +6 dB 实际峰值就是 +6 dB，相加法却压 6.5 dB）；而两段同抬时
     * 合成峰值又可能高于单段最大值。所以直接对整条响应曲线取样求最大值，再按实际峰值补偿。
     * 全部频段都是衰减或平坦时返回 0（不把整体音量抬上去）。
     */
    fun autoPreampDb(gainsDb: DoubleArray): Double {
        var maxDb = 0.0
        val samples = AUTO_CURVE_SAMPLES
        for (i in 0 until samples) {
            val pos = i.toDouble() / (samples - 1)
            val freq = freqAtLogPosition(pos)
            val response = responseDb(gainsDb, 0.0, freq, AUTO_REFERENCE_RATE)
            if (response > maxDb) maxDb = response
        }
        if (maxDb <= AUTO_HEADROOM_DB) return 0.0
        return -(maxDb + AUTO_HEADROOM_DB)
    }

    /**
     * 总前级（dB）：自动余量 + 用户手动前级，并限制在可用范围内。
     *
     * 自动余量（[autoPreampDb]）只降不升；手动前级是用户按自己的耳机/音量做的整体微调：
     * - 自动余量关闭时：总前级 = 手动前级（±12 dB），用户自行承担削波风险；
     * - 自动余量开启且有频段提升时（auto < 0）：总前级被限制在 auto 以下，即手动部分
     *   只能继续压低声压、不能反向抵消防削波余量 —— 这样「开启自动余量」就保证整条
     *   合成响应（含手动前级）峰值不超过 0 dBFS。想整体推高电平请先关闭自动余量；
     * - 自动余量开启且曲线平坦/只有衰减时（auto = 0）：手动前级可正常加到 +12 dB。
     */
    fun effectivePreampDb(
        gainsDb: DoubleArray,
        manualPreampDb: Double,
        autoHeadroom: Boolean,
    ): Double {
        val manual = clampPreamp(manualPreampDb)
        if (!autoHeadroom) return manual
        val auto = autoPreampDb(gainsDb)
        // auto < 0 时总和不得超过 auto（手动只能更小）；auto = 0 时上限回到手动前级的上限
        val ceiling = if (auto < 0.0) auto else PREAMP_LIMIT_DB
        return (auto + manual).coerceIn(MIN_EFFECTIVE_PREAMP_DB, ceiling)
    }

    /** 自动余量取样点数：对数轴 240 点 ≈ 每 1/12 倍频程一个点，足够抓到任意两段之间的峰值。 */
    private const val AUTO_CURVE_SAMPLES = 240

    /** 自动余量评估响应时的参考采样率（48 kHz，常见输出；20 kHz 以内各采样率曲线一致） */
    private const val AUTO_REFERENCE_RATE = 48000.0

    /** 总前级下限：十段全开满 +12 时自动余量约 -25 dB，留足余量 */
    private const val MIN_EFFECTIVE_PREAMP_DB = -48.0

    /** 线性增益 */
    fun dbToLinear(db: Double): Double = 10.0.pow(db / 20.0)

    /** 线性增益转 dB（0 及负值按极小值处理，避免 log(0)） */
    fun linearToDb(linear: Double): Double = 20.0 * log10(max(linear, 1e-9))

    /** 生成一组增益对应的各级双二阶系数；第 0 级已并入总前级线性增益。 */
    fun coefficients(
        gainsDb: DoubleArray,
        sampleRate: Double,
        preampDb: Double,
    ): Array<BiquadCoeffs> {
        val result =
            Array(BAND_COUNT) { i ->
                val gain = clampGain(if (i < gainsDb.size) gainsDb[i] else 0.0)
                val inputGain = if (i == 0) dbToLinear(preampDb) else 1.0
                BiquadCoeffs.peaking(sampleRate, BANDS_HZ[i], Q, gain, inputGain)
            }
        return result
    }

    /**
     * 整条均衡器（含前级）在 [freqHz] 处的幅度响应，单位 dB。
     *
     * 各段幅度相乘 → 对数域相加。用于绘制频响曲线与自测验证。
     */
    fun responseDb(
        coeffs: Array<BiquadCoeffs>,
        freqHz: Double,
        sampleRate: Double,
    ): Double {
        var total = 0.0
        for (c in coeffs) total += BiquadCoeffs.magnitudeDb(c, freqHz, sampleRate)
        return total
    }

    /** 对任意频点直接按「增益 + 前级」计算响应（不预先持有系数），供曲线预览使用。 */
    fun responseDb(
        gainsDb: DoubleArray,
        preampDb: Double,
        freqHz: Double,
        sampleRate: Double,
    ): Double {
        var total = preampDb
        for (i in 0 until minOf(gainsDb.size, BAND_COUNT)) {
            val g = clampGain(gainsDb[i])
            if (abs(g) < 0.01) continue
            val c = BiquadCoeffs.peaking(sampleRate, BANDS_HZ[i], Q, g)
            total += BiquadCoeffs.magnitudeDb(c, freqHz, sampleRate)
        }
        return total
    }

    /** 一组增益（dB）的频响采样，长度 [count]，横轴按对数等距分布 20 Hz–20 kHz。 */
    fun responseCurve(
        gainsDb: DoubleArray,
        preampDb: Double,
        sampleRate: Double,
        count: Int,
    ): DoubleArray {
        val safeCount = count.coerceAtLeast(2)
        return DoubleArray(safeCount) { i ->
            val pos = i.toDouble() / (safeCount - 1)
            responseDb(gainsDb, preampDb, freqAtLogPosition(pos), sampleRate)
        }
    }
}
