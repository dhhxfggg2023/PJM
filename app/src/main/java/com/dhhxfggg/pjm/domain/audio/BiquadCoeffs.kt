package com.dhhxfggg.pjm.domain.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 双二阶滤波器（Direct Form I 归一化系数）。
 *
 * 统一采用 RBJ Audio EQ Cookbook 的 peaking 公式：每个均衡频段就是一个峰值滤波器，
 * 频段之间串联后整体响应由 [magnitudeDb] 精确计算 —— 曲线显示、自动余量与真实处理
 * 共用同一组系数，不会出现「图上画的」和「耳朵听到的」不一致。
 */
data class BiquadCoeffs(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    companion object {
        val IDENTITY = BiquadCoeffs(1.0, 0.0, 0.0, 0.0, 0.0)

        /**
         * 峰值滤波器：在 [centerHz] 处抬升或衰减 [gainDb] 分贝，[q] 越大影响范围越窄。
         *
         * @param inputGain 额外的线性输入增益（用于把前级增益并进第一级，减少一次乘法）
         */
        fun peaking(
            sampleRate: Double,
            centerHz: Double,
            q: Double,
            gainDb: Double,
            inputGain: Double = 1.0,
        ): BiquadCoeffs {
            val negligible = abs(gainDb) < MIN_GAIN_DB
            // 频率接近或超过奈奎斯特频率时该频段无法实现，按直通处理
            if (negligible || centerHz <= 0.0 || sampleRate <= 0.0 || centerHz >= sampleRate * NYQUIST_GUARD) {
                return if (inputGain == 1.0) IDENTITY else BiquadCoeffs(inputGain, 0.0, 0.0, 0.0, 0.0)
            }
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * centerHz / sampleRate
            val alpha = sin(w0) / (2.0 * q)
            val cosW0 = cos(w0)
            val a0 = 1.0 + alpha / a
            return BiquadCoeffs(
                b0 = (1.0 + alpha * a) / a0 * inputGain,
                b1 = (-2.0 * cosW0) / a0 * inputGain,
                b2 = (1.0 - alpha * a) / a0 * inputGain,
                a1 = (-2.0 * cosW0) / a0,
                a2 = (1.0 - alpha / a) / a0,
            )
        }

        /**
         * 低架滤波器：在 [centerHz] 以下整体抬升/衰减 [gainDb] dB，用于低音调谐。
         * 采用 RBJ Audio EQ Cookbook 的 low-shelf 公式，Q 决定拐点斜率。
         */
        fun lowShelf(
            sampleRate: Double,
            centerHz: Double,
            q: Double,
            gainDb: Double,
            inputGain: Double = 1.0,
        ): BiquadCoeffs {
            if (abs(gainDb) < MIN_GAIN_DB || centerHz <= 0.0 || sampleRate <= 0.0 || centerHz >= sampleRate * NYQUIST_GUARD) {
                return if (inputGain == 1.0) IDENTITY else BiquadCoeffs(inputGain, 0.0, 0.0, 0.0, 0.0)
            }
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * centerHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
            return BiquadCoeffs(
                b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha) / a0 * inputGain,
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0) / a0 * inputGain,
                b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0 * inputGain,
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0) / a0,
                a2 = ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0,
            )
        }

        /** 单级滤波器在 [freqHz] 处的幅度响应（dB），用于频响曲线与自动余量。 */
        fun magnitudeDb(
            coeffs: BiquadCoeffs,
            freqHz: Double,
            sampleRate: Double,
        ): Double {
            val w = 2.0 * PI * freqHz / sampleRate
            val cos1 = cos(w)
            val sin1 = sin(w)
            val cos2 = cos(2.0 * w)
            val sin2 = sin(2.0 * w)
            // H(e^{jw}) = (b0 + b1 z^-1 + b2 z^-2) / (1 + a1 z^-1 + a2 z^-2)
            val numReal = coeffs.b0 + coeffs.b1 * cos1 + coeffs.b2 * cos2
            val numImag = -(coeffs.b1 * sin1 + coeffs.b2 * sin2)
            val denReal = 1.0 + coeffs.a1 * cos1 + coeffs.a2 * cos2
            val denImag = -(coeffs.a1 * sin1 + coeffs.a2 * sin2)
            val magnitudeSquared = (numReal * numReal + numImag * numImag) / (denReal * denReal + denImag * denImag)
            return 10.0 * log10(magnitudeSquared)
        }

        /** 低于该增益视为 0 dB，直接使用直通系数，避免浮点噪声与无意义的重算。 */
        private const val MIN_GAIN_DB = 0.01

        /** 中心频率超过采样率该比例时视为不可实现（接近奈奎斯特）。 */
        private const val NYQUIST_GUARD = 0.49
    }
}
