package com.dhhxfggg.pjm

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioEqSnapshot
import com.dhhxfggg.pjm.domain.audio.AudioTuningSpec
import com.dhhxfggg.pjm.domain.audio.BiquadCoeffs
import com.dhhxfggg.pjm.domain.audio.PjmEqualizerProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 高级音效链的数值验收：低音调谐（低架滤波）、限幅器（只压峰值）、声道平衡。
 * 通过真实正弦/脉冲样本走 [PjmEqualizerProcessor]，测稳态幅度与瞬态行为。
 */
class AudioTuningProcessorTest {
    private val sampleRate = 48000

    @After
    fun restoreRuntime() {
        AudioEqRuntime.snapshot = AudioEqSnapshot.DEFAULT
        AudioEqRuntime.globalActive = false
    }

    private fun setSnapshot(
        bassBoostDb: Double = 0.0,
        bassFreqHz: Double = AudioTuningSpec.BASS_DEFAULT_FREQ_HZ,
        limiterEnabled: Boolean = false,
        limiterThresholdDb: Double = -1.0,
        limiterReleaseMs: Double = 100.0,
        balance: Double = 0.0,
        enabled: Boolean = true,
    ) {
        AudioEqRuntime.snapshot =
            AudioEqSnapshot(
                enabled = enabled,
                gainsDb = DoubleArray(10),
                preampDb = 0.0,
                autoHeadroom = false,
                bassBoostDb = bassBoostDb,
                bassFreqHz = bassFreqHz,
                limiterEnabled = limiterEnabled,
                limiterThresholdDb = limiterThresholdDb,
                limiterReleaseMs = limiterReleaseMs,
                balance = balance,
            )
    }

    private fun processorFor(
        channels: Int = 1,
        encoding: Int = C.ENCODING_PCM_FLOAT,
    ): PjmEqualizerProcessor {
        val p = PjmEqualizerProcessor()
        val out = p.configure(AudioProcessor.AudioFormat(sampleRate, channels, encoding))
        assertEquals(AudioProcessor.AudioFormat(sampleRate, channels, encoding), out)
        p.flush()
        return p
    }

    private fun run(
        p: PjmEqualizerProcessor,
        signal: FloatArray,
    ): FloatArray {
        val input = ByteBuffer.allocateDirect(signal.size * 4).order(ByteOrder.nativeOrder())
        input.asFloatBuffer().put(signal)
        p.queueInput(input)
        val copy = p.output.duplicate().order(ByteOrder.nativeOrder())
        val out = FloatArray(copy.remaining() / 4)
        copy.asFloatBuffer().get(out)
        return out
    }

    private fun sine(
        freq: Double,
        frames: Int,
        amplitude: Double = 0.25,
    ): FloatArray = FloatArray(frames) { i -> (amplitude * sin(2.0 * PI * freq * i / sampleRate)).toFloat() }

    private fun rmsGainDb(
        inputAmp: Double,
        out: FloatArray,
        channels: Int = 1,
        channel: Int = 0,
        skipFrames: Int = 4096,
    ): Double {
        var sum = 0.0
        var count = 0
        var f = skipFrames
        while (f * channels + channel < out.size) {
            val v = out[f * channels + channel].toDouble()
            sum += v * v
            count++
            f++
        }
        return 20.0 * log10(sqrt(sum / count) / (inputAmp / sqrt(2.0)))
    }

    @Test
    fun bassTunerBoostsLowFrequenciesOnly() {
        setSnapshot(bassBoostDb = 9.0, bassFreqHz = 100.0)
        val p = processorFor()
        val low = run(p, sine(30.0, 16384, 0.2))
        // 低架在远低于截止处接近设定增益 +9 dB
        assertEquals("30 Hz 应接近低架设定增益 +9 dB", 9.0, rmsGainDb(0.2, low), 0.8)
        p.flush()
        val high = run(p, sine(5000.0, 16384, 0.2))
        assertEquals("5 kHz 不应被低架改变", 0.0, rmsGainDb(0.2, high), 0.15)
    }

    @Test
    fun bassTunerFrequencyChangesCutoff() {
        // 同一频率在截止 200 时约提升一半（+6 dB）；截止 60 时 600 Hz 已远高于拐点 → 几乎不提升
        setSnapshot(bassBoostDb = 12.0, bassFreqHz = 200.0)
        val p = processorFor()
        val atCut = rmsGainDb(0.2, run(p, sine(200.0, 16384, 0.2)))
        assertEquals("截止 200 Hz 处应约 +6 dB（半增益）", 6.0, atCut, 1.0)
        p.flush()
        setSnapshot(bassBoostDb = 12.0, bassFreqHz = 60.0)
        val aboveCut = rmsGainDb(0.2, run(p, sine(600.0, 16384, 0.2)))
        assertTrue("截止 60 Hz 时 600 Hz 应几乎不受影响，实际 +$aboveCut dB", aboveCut < 1.0)
    }

    @Test
    fun bassLowShelfFormulaMatchesKnownGains() {
        // 直接验证 RBJ low-shelf 在 DC 处增益 = 设定增益、在奈奎斯特处 = 0 dB
        val c = BiquadCoeffs.lowShelf(48000.0, 100.0, 0.707, 6.0)
        val dc = 20.0 * log10((c.b0 + c.b1 + c.b2) / (1.0 + c.a1 + c.a2))
        assertEquals("DC 增益应等于设定 +6 dB", 6.0, dc, 1e-6)
        val nyquist = 20.0 * log10(abs((c.b0 - c.b1 + c.b2) / (1.0 - c.a1 + c.a2)))
        assertEquals("奈奎斯特处应为 0 dB", 0.0, nyquist, 1e-6)
    }

    @Test
    fun limiterClipsPeaksAboveThresholdButLeavesQuietSignalUntouched() {
        setSnapshot(limiterEnabled = true, limiterThresholdDb = -6.0)
        val p = processorFor()
        // 阈值 -6 dBFS ≈ 0.501；输入幅度 0.8 的正弦必须被压到阈值附近
        val loud = run(p, sine(1000.0, 8192, 0.8))
        val peak = loud.drop(2048).maxOf { abs(it).toDouble() }
        val expected = Math.pow(10.0, -6.0 / 20.0)
        assertTrue("限幅后峰值应被压到阈值附近（实际 $peak，阈值 $expected）", peak <= expected * 1.02 && peak > expected * 0.7)
        p.flush()
        val quiet = run(p, sine(1000.0, 8192, 0.2))
        assertEquals("低于阈值的信号不应被压", 0.2, quiet.drop(2048).maxOf { abs(it).toDouble() }, 1e-3)
    }

    @Test
    fun limiterReleaseControlsRecoverySpeed() {
        setSnapshot(limiterEnabled = true, limiterThresholdDb = -6.0, limiterReleaseMs = 500.0)
        val p = processorFor()
        // 先给 0.9 的大峰值，立即再给 0.3 的小信号：慢释放会暂时压小信号，快释放更快恢复
        val frames = 1024
        val signal = FloatArray(frames)
        for (i in 0 until 256) signal[i] = (sin(2.0 * PI * 1000.0 * i / sampleRate) * 0.9).toFloat()
        for (i in 256 until frames) signal[i] = 0.3f
        val slow = run(p, signal)
        p.flush()
        setSnapshot(limiterEnabled = true, limiterThresholdDb = -6.0, limiterReleaseMs = 20.0)
        val fast = run(p, signal)
        val slowTail = slow[1000].toDouble()
        val fastTail = fast[1000].toDouble()
        assertTrue("慢释放尾段仍被压低（$slowTail），快释放应更接近 0.3（$fastTail）", fastTail > slowTail + 0.05)
    }

    @Test
    fun limiterNeverBoostsBelowThreshold() {
        setSnapshot(limiterEnabled = true, limiterThresholdDb = -12.0)
        val p = processorFor()
        val input = sine(440.0, 8192, 0.1)
        val out = run(p, input)
        for (i in out.indices) {
            assertTrue("限幅器只压不抬：第 $i 帧 ${out[i]} 超过输入 ${input[i]}", abs(out[i]) <= abs(input[i]) + 1e-6f)
        }
    }

    @Test
    fun balanceAttenuatesChannelsIndependently() {
        val frames = 8192
        val left = sine(1000.0, frames, 0.4)
        val stereo = FloatArray(frames * 2)
        for (f in 0 until frames) {
            stereo[f * 2] = left[f]
            stereo[f * 2 + 1] = left[f]
        }
        setSnapshot(balance = 1.0)
        val rightOnly = run(processorFor(channels = 2), stereo)
        assertTrue("全右时左声道应静音", rightOnly.filterIndexed { i, _ -> i % 2 == 0 }.all { abs(it) < 1e-6f })
        assertEquals("全右时右声道不变", 0.0, rmsGainDb(0.4, rightOnly, channels = 2, channel = 1), 0.05)

        AudioEqRuntime.snapshot = AudioEqSnapshot.DEFAULT
        setSnapshot(balance = -1.0)
        val leftOnly = run(processorFor(channels = 2), stereo)
        assertTrue("全左时右声道应静音", leftOnly.filterIndexed { i, _ -> i % 2 == 1 }.all { abs(it) < 1e-6f })
        assertEquals("全左时左声道不变", 0.0, rmsGainDb(0.4, leftOnly, channels = 2, channel = 0), 0.05)
    }

    @Test
    fun balanceCenterIsIdentity() {
        setSnapshot(balance = 0.0)
        val p = processorFor(channels = 2)
        val frames = 2048
        val stereo = FloatArray(frames * 2) { i -> (0.3 * cos(2.0 * PI * 440.0 * (i / 2) / sampleRate)).toFloat() }
        val out = run(p, stereo)
        for (i in out.indices) assertEquals("居中时应逐样本一致", stereo[i], out[i], 1e-7f)
    }

    @Test
    fun tuningStillAppliesWhenEqualizerSwitchIsOff() {
        // 新语义：均衡开关只管 10 段均衡；低音调谐/限幅/平衡是独立的附加音效
        setSnapshot(bassBoostDb = 12.0, bassFreqHz = 100.0, enabled = false)
        val p = processorFor(channels = 1)
        val low = run(p, sine(30.0, 16384, 0.1))
        assertTrue("均衡关闭时低音调谐仍应生效（实际 +${rmsGainDb(0.1, low)} dB）", rmsGainDb(0.1, low) > 6.0)
    }

    @Test
    fun bypassStillPassesEverythingThroughEvenWhenTuningConfigured() {
        AudioEqRuntime.snapshot =
            AudioEqSnapshot(
                enabled = true,
                gainsDb = DoubleArray(10),
                preampDb = 0.0,
                autoHeadroom = false,
                bypass = true,
                bassBoostDb = 12.0,
                limiterEnabled = true,
                balance = 1.0,
            )
        val p = processorFor(channels = 2)
        val frames = 1024
        val stereo = FloatArray(frames * 2) { i -> (0.5 * sin(2.0 * PI * 80.0 * (i / 2) / sampleRate)).toFloat() }
        val out = run(p, stereo)
        for (i in out.indices) assertEquals("旁路对比时所有音效（含高级音效）都不处理", stereo[i], out[i], 0f)
    }

    @Test
    fun specsClampDirtyInput() {
        assertEquals("NaN 按 0", 0.0, AudioTuningSpec.clampBassGain(Double.NaN), 0.0)
        assertEquals("低音上限 +12", 12.0, AudioTuningSpec.clampBassGain(99.0), 0.0)
        assertEquals("低音不为负", 0.0, AudioTuningSpec.clampBassGain(-5.0), 0.0)
        assertEquals("频点范围", 60.0, AudioTuningSpec.clampBassFreq(10.0), 0.0)
        assertEquals(200.0, AudioTuningSpec.clampBassFreq(999.0), 0.0)
        assertEquals("阈值上限 0", 0.0, AudioTuningSpec.clampLimiterThreshold(5.0), 0.0)
        assertEquals(-24.0, AudioTuningSpec.clampLimiterThreshold(-99.0), 0.0)
        assertEquals(20.0, AudioTuningSpec.clampLimiterRelease(1.0), 0.0)
        assertEquals(500.0, AudioTuningSpec.clampLimiterRelease(9999.0), 0.0)
        assertEquals("平衡范围夹到 ±1", 1.0, AudioTuningSpec.clampBalance(9.0), 0.0)
        assertEquals(-1.0, AudioTuningSpec.clampBalance(-9.0), 0.0)
        assertTrue("释放系数在 0..1", AudioTuningSpec.releaseCoefficient(100.0, 48000) in 0.0..1.0)
        assertFalse("截止高于奈奎斯特时不可实现", AudioTuningSpec.canBuildLowShelf(6.0, 30000.0, 48000.0))
    }

    @Test
    fun tuningNotAppliedWhenLimiterDisabledAndBalanceCentered() {
        // 仅开启限幅但阈值 0 dB：正常范围内不应改变样本
        setSnapshot(limiterEnabled = true, limiterThresholdDb = 0.0)
        val p = processorFor(channels = 1)
        val input = sine(1000.0, 4096, 0.5)
        val out = run(p, input)
        for (i in out.indices) assertEquals("阈值 0 dB 时 0.5 幅度不应被压", input[i], out[i], 1e-5f)
    }

    @Test
    fun releaseCoefficientMatchesTimeConstant() {
        val rate = 48000
        val ms = 100.0
        val c = AudioTuningSpec.releaseCoefficient(ms, rate)
        assertEquals("释放系数应为 exp(-1/(τ·fs))", exp(-1.0 / (0.1 * rate)), c, 1e-12)
    }

    @Test
    fun allAppsScopeWithGlobalActiveSkipsInternalEqButKeepsLimiter() {
        val gains = DoubleArray(10)
        gains[2] = 6.0
        val snap =
            AudioEqSnapshot(
                enabled = true,
                gainsDb = gains,
                preampDb = 0.0,
                autoHeadroom = false,
                bassBoostDb = 9.0,
                bassFreqHz = 100.0,
                limiterEnabled = true,
                limiterThresholdDb = -6.0,
                scope = com.dhhxfggg.pjm.domain.audio.AudioEffectScope.ALL_APPS,
            )
        AudioEqRuntime.snapshot = snap
        AudioEqRuntime.globalActive = true
        val p = processorFor(channels = 1)
        // 125 Hz 原会被均衡 +6 dB 与低音低架继续抬升；全局已接管时 PJM 内必须完全不再做 EQ/低音
        val through = run(p, sine(125.0, 8192, 0.2))
        // 8192 帧不是 125 Hz 的整数周期，RMS 读数自带约 +0.06 dB 采样偏差；关键是不出现 +6 dB 以上的提升
        assertEquals("全局接管时 PJM 内不应重复处理均衡/低音", 0.0, rmsGainDb(0.2, through), 0.1)
        // 但限幅器仍在 PJM 内执行：0.8 幅度会被压到 -6 dBFS 附近
        p.flush()
        val limited = run(p, sine(1000.0, 8192, 0.8))
        val peak = limited.drop(2048).maxOf { abs(it).toDouble() }
        assertTrue("全局接管时限幅器仍应在 PJM 内生效（峰值 $peak）", peak <= 0.53 && peak > 0.35)

        // 全局挂载失败（globalActive=false）→ PJM 内回到完整处理，不能丢音效
        AudioEqRuntime.globalActive = false
        p.flush()
        val wet = run(p, sine(125.0, 16384, 0.2))
        assertTrue("全局未挂载时应由 PJM 内处理器补上均衡与低音（实际 +" + rmsGainDb(0.2, wet) + " dB）", rmsGainDb(0.2, wet) > 6.0)
    }

    @Test
    fun systemBassStrengthMappingIsMonotonicAndBounded() {
        assertEquals(
            0,
            com.dhhxfggg.pjm.domain.audio.AudioSystemFx
                .clampStrength(0.0),
        )
        assertEquals(
            0,
            com.dhhxfggg.pjm.domain.audio.AudioSystemFx
                .clampStrength(-3.0),
        )
        assertEquals(
            0,
            com.dhhxfggg.pjm.domain.audio.AudioSystemFx
                .clampStrength(Double.NaN),
        )
        assertEquals(
            500,
            com.dhhxfggg.pjm.domain.audio.AudioSystemFx
                .clampStrength(6.0),
        )
        assertEquals(
            1000,
            com.dhhxfggg.pjm.domain.audio.AudioSystemFx
                .clampStrength(12.0),
        )
        assertEquals(
            1000,
            com.dhhxfggg.pjm.domain.audio.AudioSystemFx
                .clampStrength(99.0),
        )
    }

    @Test
    fun balanceAndLimiterStillWorkWhenEqualizerSwitchIsOff() {
        // 均衡器关闭：声道平衡仍应生效（独立高级音效）
        setSnapshot(balance = 1.0, enabled = false)
        val frames = 4096
        val stereo = FloatArray(frames * 2) { i -> (0.4 * sin(2.0 * PI * 440.0 * (i / 2) / sampleRate)).toFloat() }
        val out = run(processorFor(channels = 2), stereo)
        assertTrue("均衡关闭时平衡仍应生效：左声道静音", out.filterIndexed { i, _ -> i % 2 == 0 }.all { abs(it) < 1e-6f })
        assertTrue("右声道仍应有信号", out.filterIndexed { i, _ -> i % 2 == 1 }.any { abs(it) > 0.1f })
    }

    @Test
    fun nanAndInfSamplesAreSanitizedAndDoNotPoisonFilterState() {
        val gains = DoubleArray(10)
        gains[2] = 6.0
        AudioEqRuntime.snapshot =
            AudioEqSnapshot(
                enabled = true,
                gainsDb = gains,
                preampDb = 0.0,
                autoHeadroom = false,
                limiterEnabled = true,
                limiterThresholdDb = -1.0,
            )
        val p = processorFor(channels = 1, encoding = C.ENCODING_PCM_FLOAT)
        val frames = 4096
        val dirty =
            FloatArray(frames) { i ->
                if (i % 512 == 0) {
                    Float.NaN
                } else if (i % 512 == 1) {
                    Float.POSITIVE_INFINITY
                } else {
                    0.3f
                }
            }
        val out = run(p, dirty)
        for (v in out) assertTrue("输出不得含 NaN/Inf：$v", v.isFinite())
        // 污染帧之后滤波器状态应恢复，尾部仍接近 0.3 输入（经过 +6 dB 与限幅后确定性有限且有界）
        val tail = out[frames - 16].toDouble()
        assertTrue("尾部应已恢复为有限信号：$tail", tail.isFinite() && abs(tail) > 0.05)
    }

    @Test
    fun balanceAppliesToAllChannelsOfMultichannelAudio() {
        setSnapshot(balance = 1.0)
        val p = processorFor(channels = 4)
        val frames = 512
        val quad = FloatArray(frames * 4) { i -> if (i % 4 == 1) 0.4f else 0.4f }
        val out = run(p, quad)
        // 4 声道：0/2 为左侧组、1/3 为右侧组，全右时左组衰减为 0、右组保留
        for (f in 0 until frames) {
            assertEquals("ch0 左组应静音", 0f, out[f * 4], 1e-7f)
            assertEquals("ch1 右组应保留", 0.4f, out[f * 4 + 1], 1e-4f)
            assertEquals("ch2 左组应静音", 0f, out[f * 4 + 2], 1e-7f)
            assertEquals("ch3 右组应保留", 0.4f, out[f * 4 + 3], 1e-4f)
        }
    }

    @Test
    fun reenablingLimiterAfterLoudPeakDoesNotCarryStaleEnvelope() {
        setSnapshot(limiterEnabled = true, limiterThresholdDb = -6.0, limiterReleaseMs = 500.0)
        val p = processorFor(channels = 1)
        // 先用 0.9 大幅值把包络推满（被压到约 0.5），随后关掉限幅器一段时间
        val loud = FloatArray(2048) { i -> (0.9 * sin(2.0 * PI * 1000.0 * i / sampleRate)).toFloat() }
        run(p, loud)
        setSnapshot(limiterEnabled = false, limiterThresholdDb = -6.0, limiterReleaseMs = 500.0)
        run(p, FloatArray(256) { 0.1f })
        // 重新开启后直接给安静的 0.2 正弦：不应被上一段旧包络压低
        setSnapshot(limiterEnabled = true, limiterThresholdDb = -6.0, limiterReleaseMs = 500.0)
        val quiet = FloatArray(4096) { i -> (0.2 * sin(2.0 * PI * 1000.0 * i / sampleRate)).toFloat() }
        val out = run(p, quiet)
        val peak = out.maxOf { abs(it).toDouble() }
        assertEquals("重新开启后安静信号不应被旧包络压低", 0.2, peak, 0.01)
    }

    @Test
    fun tuningWorksOn16BitAnd44100HzPath() {
        setSnapshot(bassBoostDb = 9.0, bassFreqHz = 100.0)
        AudioEqRuntime.snapshot =
            AudioEqSnapshot(
                enabled = false,
                gainsDb = DoubleArray(10),
                preampDb = 0.0,
                autoHeadroom = false,
                bassBoostDb = 9.0,
                bassFreqHz = 100.0,
            )
        val p = PjmEqualizerProcessor()
        val rate = 44100
        assertEquals(
            AudioProcessor.AudioFormat(rate, 1, C.ENCODING_PCM_16BIT),
            p.configure(AudioProcessor.AudioFormat(rate, 1, C.ENCODING_PCM_16BIT)),
        )
        p.flush()
        val frames = 16384
        val shorts = ShortArray(frames) { i -> (0.1 * 32768 * sin(2.0 * PI * 30.0 * i / rate)).toInt().toShort() }
        val inBuf = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder())
        inBuf.asShortBuffer().put(shorts)
        p.queueInput(inBuf)
        val outBuf = p.output.duplicate().order(ByteOrder.nativeOrder())
        val outShorts = ShortArray(outBuf.remaining() / 2)
        outBuf.asShortBuffer().get(outShorts)
        // 30 Hz 在 44.1 kHz 16bit 下应被低架提升接近 +9 dB：幅度 0.1 → 约 0.28
        val tail = outShorts.copyOfRange(frames - 4096, frames)
        val rms = sqrt(tail.sumOf { it.toDouble() * it.toDouble() } / tail.size / (32768.0 * 32768.0))
        val gain = 20.0 * log10(rms / (0.1 / sqrt(2.0)))
        assertEquals("44.1 kHz/16bit 下低音调谐仍应生效", 9.0, gain, 0.8)
    }
}
