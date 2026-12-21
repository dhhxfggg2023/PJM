package com.dhhxfggg.pjm.domain.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Media3 音频处理器：把 10 段图形均衡 + 前级应用到解码后的 PCM 上。
 *
 * ### 为什么挂在 AudioProcessor 而不是系统 AudioEffect
 * 系统 Equalizer 的频段数、中心频率、增益范围由厂商 DSP 决定，同一套设置在不同手机上
 * 听到的完全不同；session 0 全局效果还被标记为弃用。AudioProcessor 直接处理浮点/16 位 PCM，
 * 频响由 [EqualizerSpec] 精确决定，曲线显示与真实处理共用同一组双二阶系数。
 *
 * ### 线程与实时性
 * - [queueInput] 在 Media3 的音频线程调用；设置更新来自主线程，通过 [AudioEqRuntime.snapshot]
 *   这个 volatile 引用交接，无锁、无阻塞。
 * - 快照变了才重算系数（10 个 biquad，代价可忽略）；每帧只做乘加。
 * - 旁路或全平时整段 memcpy 透传，16 位样本逐位不变。
 * - 输出为浮点运算后夹到 ±1.0 再写回原格式，避免溢出回绕成爆音。
 */
@UnstableApi
internal class PjmEqualizerProcessor : BaseAudioProcessor() {
    /** 每个声道、每级滤波器两个状态量（转置直接 II 型） */
    private var state: Array<DoubleArray> = emptyArray()

    private var compiledSnapshot: AudioEqSnapshot? = null
    private var compiledRate: Int = 0
    private var compiled: Compiled? = null

    /** 一组已按当前采样率算好的系数与旁路标记 */
    private class Compiled(
        val coeffs: Array<BiquadCoeffs>,
        val identity: Boolean,
    )

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val encoding = inputAudioFormat.encoding
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) {
            // 不支持的编码（如 24/32 位整型）不接管：返回 NOT_SET 让管线跳过本处理器，绝不中断播放
            return AudioProcessor.AudioFormat.NOT_SET
        }
        if (inputAudioFormat.sampleRate <= 0 || inputAudioFormat.channelCount <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        // 切歌、seek、循环回绕都会 flush：清掉滤波器历史，避免上一段的余振带进新音频
        resetState()
    }

    override fun onReset() {
        resetState()
        compiledSnapshot = null
        compiledRate = 0
        compiled = null
    }

    private fun resetState() {
        val channels = state.size
        for (ch in 0 until channels) state[ch].fill(0.0)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val format = inputAudioFormat
        val channels = format.channelCount
        val rate = format.sampleRate
        val frameBytes = format.bytesPerFrame
        if (frameBytes <= 0) return
        val remaining = inputBuffer.remaining()
        val frames = remaining / frameBytes
        if (frames <= 0) return
        val out = replaceOutputBuffer(frames * frameBytes)

        val snap = AudioEqRuntime.snapshot
        val c = resolveCompiled(snap, rate)
        if (c.identity || c.coeffs.isEmpty()) {
            // 直通：逐字节拷贝，关闭/旁路时输出与输入完全一致
            val bytes = ByteArray(frames * frameBytes)
            inputBuffer.get(bytes)
            out.put(bytes)
            out.flip()
            return
        }

        val coeffs = c.coeffs
        val stageCount = coeffs.size
        if (state.size != channels) state = Array(channels) { DoubleArray(stageCount * 2) }
        when (format.encoding) {
            C.ENCODING_PCM_16BIT -> {
                for (frame in 0 until frames) {
                    for (ch in 0 until channels) {
                        val x = inputBuffer.getShort() / PCM16_SCALE
                        val y = processChannel(state[ch], coeffs, x)
                        out.putShort(clampToPcm16(y))
                    }
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                for (frame in 0 until frames) {
                    for (ch in 0 until channels) {
                        val x = inputBuffer.getFloat().toDouble()
                        val y = processChannel(state[ch], coeffs, x)
                        out.putFloat(y.coerceIn(-1.0, 1.0).toFloat())
                    }
                }
            }
            else -> {
                // onConfigure 已经挡掉其它编码；这里只做兜底透传
                out.put(inputBuffer)
            }
        }
        out.flip()
    }

    private fun resolveCompiled(
        snap: AudioEqSnapshot,
        sampleRate: Int,
    ): Compiled {
        val cached = compiled
        if (cached != null && compiledSnapshot === snap && compiledRate == sampleRate) return cached
        val fresh =
            if (snap.passthrough) {
                Compiled(emptyArray(), identity = true)
            } else {
                val gains = DoubleArray(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(snap.gainsDb.getOrElse(i) { 0.0 }) }
                val preamp = EqualizerSpec.effectivePreampDb(gains, snap.preampDb, snap.autoHeadroom)
                val coeffs = EqualizerSpec.coefficients(gains, sampleRate.toDouble(), preamp)
                val identity =
                    abs(preamp) < IDENTITY_DB_EPS &&
                        gains.all { abs(it) < IDENTITY_DB_EPS }
                Compiled(coeffs, identity)
            }
        compiledSnapshot = snap
        compiledRate = sampleRate
        compiled = fresh
        return fresh
    }

    /** 转置直接 II 型：每级只用两个状态，数值稳定；全部用 Double，避免 16 位量化误差累积。 */
    private fun processChannel(
        z: DoubleArray,
        coeffs: Array<BiquadCoeffs>,
        input: Double,
    ): Double {
        var x = input
        var i = 0
        val n = coeffs.size
        while (i < n) {
            val c = coeffs[i]
            val s1Index = i * 2
            val s1 = z[s1Index]
            val s2 = z[s1Index + 1]
            val y = c.b0 * x + s1
            z[s1Index] = c.b1 * x - c.a1 * y + s2
            z[s1Index + 1] = c.b2 * x - c.a2 * y
            x = y
            i++
        }
        return x
    }

    private fun clampToPcm16(sample: Double): Short {
        if (sample.isNaN()) return 0
        val scaled = (sample * PCM16_SCALE).roundToInt()
        return scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    private companion object {
        const val PCM16_SCALE = 32768.0
        const val IDENTITY_DB_EPS = 0.005
    }
}
