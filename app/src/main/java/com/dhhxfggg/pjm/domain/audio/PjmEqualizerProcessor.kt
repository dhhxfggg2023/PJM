package com.dhhxfggg.pjm.domain.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Media3 音频处理器：把一整套音效应用到解码后的 PCM 上。
 *
 * ### 处理顺序（与听感一致）
 * 1. 10 段图形均衡（含手动前级与自动余量，前级并入第一级系数）
 * 2. 低音调谐（Bass Tuner）：低架滤波器，在截止频率以下整体提升低频
 * 3. 声道平衡（Balance）：仅立体声生效，左/右按比例衰减
 * 4. 限幅器（Limiter）：瞬时峰值检测 + 可调释放包络，只压超过阈值的峰值
 *
 * ### 为什么挂在 AudioProcessor 而不是系统 AudioEffect
 * 系统效果器的频段数、曲线与开关由厂商 DSP 决定；AudioProcessor 直接处理浮点/16 位 PCM，
 * 频响由 [EqualizerSpec] 与 [AudioTuningSpec] 精确决定，曲线显示与真实处理共用同一组系数。
 *
 * ### 线程与实时性
 * - [queueInput] 在 Media3 的音频线程调用；设置更新来自主线程，通过 [AudioEqRuntime.snapshot]
 *   这个 volatile 引用交接，无锁、无阻塞。
 * - 快照变了才重算系数；每帧只做乘加。
 * - 旁路、关闭或全平且无其它处理时整段逐字节透传，输出与输入完全一致。
 * - 输出为浮点运算后夹到 ±1.0 再写回原格式，避免溢出回绕成爆音；16 位用饱和夹取。
 */
@UnstableApi
internal class PjmEqualizerProcessor : BaseAudioProcessor() {
    /** 每个声道、每级滤波器两个状态量（转置直接 II 型）；低音低架滤波器追加在均衡段之后 */
    private var state: Array<DoubleArray> = emptyArray()

    /** 限幅器包络（所有声道共用，按帧峰值检测） */
    private var limiterEnvelope: Double = 0.0

    /** 单帧各声道样本的临时缓冲 */
    private var frame: DoubleArray = DoubleArray(0)

    private var compiledSnapshot: AudioEqSnapshot? = null
    private var compiledRate: Int = 0
    private var compiledChannels: Int = 0
    private var compiledGlobal: Boolean = false
    private var lastLimiterSignature: Int = 0
    private var compiled: Compiled? = null

    /** 一组已按当前采样率算好的处理参数与旁路标记 */
    private class Compiled(
        val stages: Array<BiquadCoeffs>,
        val limiterEnabled: Boolean,
        val thresholdLinear: Double,
        val releaseCoefficient: Double,
        val balance: Double,
        val balanceActive: Boolean,
        val identity: Boolean,
        /** 限幅器行为签名（开关/阈值/释放）：变化时清空包络，避免停用期间冻结的旧包络污染新设置 */
        val limiterSignature: Int = 0,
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

    @Suppress("DEPRECATION")
    override fun onFlush() {
        // 切歌、seek、循环回绕都会 flush：清掉滤波器历史与限幅包络，避免上一段的余振带进新音频
        resetState()
    }

    override fun onReset() {
        resetState()
        compiledSnapshot = null
        compiledRate = 0
        compiledChannels = 0
        compiled = null
    }

    private fun resetState() {
        for (ch in state.indices) state[ch].fill(0.0)
        limiterEnvelope = 0.0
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
        val c = resolveCompiled(snap, AudioEqRuntime.globalActive, rate, channels)
        if (c.identity) {
            // 直通：逐字节拷贝，关闭/旁路/中性设置时输出与输入完全一致
            val bytes = ByteArray(frames * frameBytes)
            inputBuffer.get(bytes)
            out.put(bytes)
            out.flip()
            return
        }

        when (format.encoding) {
            C.ENCODING_PCM_16BIT -> {
                for (f in 0 until frames) {
                    for (ch in 0 until channels) {
                        frame[ch] = inputBuffer.getShort() / PCM16_SCALE
                    }
                    processFrame(c, channels)
                    for (ch in 0 until channels) {
                        out.putShort(clampToPcm16(frame[ch]))
                    }
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                for (f in 0 until frames) {
                    for (ch in 0 until channels) {
                        val raw = inputBuffer.getFloat().toDouble()
                        // 非有限值（NaN/Inf）进入 IIR 状态会污染后续整段音频，一律按静音处理
                        frame[ch] = if (raw.isFinite()) raw else 0.0
                    }
                    processFrame(c, channels)
                    for (ch in 0 until channels) {
                        out.putFloat(frame[ch].coerceIn(-1.0, 1.0).toFloat())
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

    /** 处理一帧（各声道样本在 [frame] 中原地替换）。 */
    private fun processFrame(
        c: Compiled,
        channels: Int,
    ) {
        val stages = c.stages
        val stageCount = stages.size
        if (stageCount > 0) {
            for (ch in 0 until channels) {
                val z = state[ch]
                var x = frame[ch]
                var i = 0
                while (i < stageCount) {
                    val cs = stages[i]
                    val s1Index = i * 2
                    val s1 = z[s1Index]
                    val s2 = z[s1Index + 1]
                    val y = cs.b0 * x + s1
                    z[s1Index] = cs.b1 * x - cs.a1 * y + s2
                    z[s1Index + 1] = cs.b2 * x - cs.a2 * y
                    x = y
                    i++
                }
                frame[ch] = x
            }
        }
        if (c.balanceActive) {
            // balance ∈ [-1, 1]：向右推衰减左侧声道，向左推衰减右侧声道，居中时均为 1。
            // 立体声按 L/R；多声道按常见布局（每对相邻声道为一组左右：FL/FR、FC/LFE、SL/SR…）
            val leftGain = if (c.balance > 0.0) 1.0 - c.balance else 1.0
            val rightGain = if (c.balance < 0.0) 1.0 + c.balance else 1.0
            var ch = 0
            while (ch < channels) {
                val leftSide = ch % 2 == 0
                frame[ch] *= if (leftSide) leftGain else rightGain
                ch++
            }
        }
        if (c.limiterEnabled) {
            var peak = 0.0
            for (ch in 0 until channels) {
                val v = abs(frame[ch])
                if (v > peak) peak = v
            }
            // 瞬时启动（峰值立刻被包络抓住）、指数释放（包络向峰值回落）
            if (peak >= limiterEnvelope) {
                limiterEnvelope = peak
            } else {
                limiterEnvelope = peak + c.releaseCoefficient * (limiterEnvelope - peak)
            }
            var gain = 1.0
            if (limiterEnvelope > c.thresholdLinear && limiterEnvelope > 0.0) {
                gain = c.thresholdLinear / limiterEnvelope
            }
            for (ch in 0 until channels) frame[ch] *= gain
        }
    }

    private fun resolveCompiled(
        snap: AudioEqSnapshot,
        globalActive: Boolean,
        sampleRate: Int,
        channels: Int,
    ): Compiled {
        val cached = compiled
        if (cached != null && compiledSnapshot === snap && compiledRate == sampleRate && compiledChannels == channels && compiledGlobal == globalActive) return cached
        val fresh =
            if (snap.passthrough) {
                Compiled(emptyArray(), limiterEnabled = false, thresholdLinear = 1.0, releaseCoefficient = 0.0, balance = 0.0, balanceActive = false, identity = true)
            } else {
                buildCompiled(snap, globalHandlesEq = snap.globalHandlesEqAndBass && globalActive, sampleRate = sampleRate, channels = channels)
            }
        if (state.size != channels || state.firstOrNull()?.size != fresh.stages.size * 2) {
            state = Array(channels) { DoubleArray(fresh.stages.size * 2) }
            limiterEnvelope = 0.0
        }
        if (frame.size != channels) frame = DoubleArray(channels)
        if (fresh.limiterSignature != lastLimiterSignature) {
            // 开关、阈值或释放时间变了：丢弃旧包络，避免上一段爆音的包络拖累新设置
            limiterEnvelope = 0.0
            lastLimiterSignature = fresh.limiterSignature
        }
        compiledSnapshot = snap
        compiledRate = sampleRate
        compiledChannels = channels
        compiledGlobal = globalActive
        compiled = fresh
        return fresh
    }

    private fun buildCompiled(
        snap: AudioEqSnapshot,
        globalHandlesEq: Boolean,
        sampleRate: Int,
        channels: Int,
    ): Compiled {
        val stages = ArrayList<BiquadCoeffs>(EqualizerSpec.BAND_COUNT + 1)
        // 均衡开关只管 10 段均衡（含前级/自动余量）；全局系统链已接管均衡与低音时跳过这两段
        if (snap.enabled && !globalHandlesEq) {
            val gains = DoubleArray(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(snap.gainsDb.getOrElse(i) { 0.0 }) }
            val preamp = EqualizerSpec.effectivePreampDb(gains, snap.preampDb, snap.autoHeadroom)
            val bands = EqualizerSpec.coefficients(gains, sampleRate.toDouble(), preamp)
            for (band in bands) {
                if (band != BiquadCoeffs.IDENTITY) stages.add(band)
            }
        }
        // 低音调谐独立于均衡开关（它是低架滤波，不属于均衡增益表）；全局实际接管时才跳过
        val bassGain = if (globalHandlesEq) 0.0 else AudioTuningSpec.clampBassGain(snap.bassBoostDb)
        val bassFreq = AudioTuningSpec.clampBassFreq(snap.bassFreqHz)
        if (AudioTuningSpec.canBuildLowShelf(bassGain, bassFreq, sampleRate.toDouble())) {
            val bass = BiquadCoeffs.lowShelf(sampleRate.toDouble(), bassFreq, AudioTuningSpec.BASS_Q, bassGain)
            if (bass != BiquadCoeffs.IDENTITY) stages.add(bass)
        }
        val thresholdDb = AudioTuningSpec.clampLimiterThreshold(snap.limiterThresholdDb)
        val limiterEnabled = snap.limiterEnabled
        val thresholdLinear = EqualizerSpec.dbToLinear(thresholdDb)
        val release = AudioTuningSpec.releaseCoefficient(snap.limiterReleaseMs, sampleRate)
        val balance = AudioTuningSpec.clampBalance(snap.balance)
        val balanceActive = channels >= 2 && abs(balance) > 1e-6
        val identity = stages.isEmpty() && !limiterEnabled && !balanceActive
        return Compiled(
            stages = stages.toTypedArray(),
            limiterEnabled = limiterEnabled,
            thresholdLinear = thresholdLinear,
            releaseCoefficient = release,
            balance = balance,
            balanceActive = balanceActive,
            identity = identity,
            limiterSignature = if (limiterEnabled) LIMITER_SIG_BASE + thresholdDb.hashCode() * 31 + snap.limiterReleaseMs.hashCode() else 0,
        )
    }

    private fun clampToPcm16(sample: Double): Short {
        if (sample.isNaN()) return 0
        val scaled = (sample * PCM16_SCALE).roundToInt()
        return scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    private companion object {
        const val PCM16_SCALE = 32768.0
        const val LIMITER_SIG_BASE = 0x40000000
    }
}
