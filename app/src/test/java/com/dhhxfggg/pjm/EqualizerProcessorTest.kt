package com.dhhxfggg.pjm

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.dhhxfggg.pjm.domain.audio.AudioEqRuntime
import com.dhhxfggg.pjm.domain.audio.AudioEqSnapshot
import com.dhhxfggg.pjm.domain.audio.EqualizerSpec
import com.dhhxfggg.pjm.domain.audio.PjmEqualizerProcessor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 10 段均衡器 DSP 的行为测试。
 *
 * 这些是数值验收：不是「函数被调用了」，而是把真实的正弦样本喂给
 * [PjmEqualizerProcessor]，测输出幅度/稳态误差，确认频响、前级、自动余量、
 * 旁路与关闭透传都符合设计。
 */
class EqualizerProcessorTest {
    private val sampleRate = 48000

    @After
    fun restoreRuntime() {
        AudioEqRuntime.snapshot = AudioEqSnapshot.DEFAULT
    }

    private fun setSnapshot(
        gains: DoubleArray,
        preampDb: Double = 0.0,
        enabled: Boolean = true,
        autoHeadroom: Boolean = false,
        bypass: Boolean = false,
    ) {
        AudioEqRuntime.snapshot = AudioEqSnapshot(enabled = enabled, gainsDb = gains, preampDb = preampDb, autoHeadroom = autoHeadroom, bypass = bypass)
    }

    private fun processorFor(
        encoding: Int = C.ENCODING_PCM_16BIT,
        channels: Int = 2,
    ): PjmEqualizerProcessor {
        val processor = PjmEqualizerProcessor()
        val out = processor.configure(AudioProcessor.AudioFormat(sampleRate, channels, encoding))
        assertEquals("支持的 PCM 编码应原样输出格式", AudioProcessor.AudioFormat(sampleRate, channels, encoding), out)
        processor.flush()
        return processor
    }

    private fun ByteBuffer.floats(): FloatArray {
        val copy = duplicate().order(ByteOrder.nativeOrder())
        val arr = FloatArray(copy.remaining() / 4)
        for (i in arr.indices) arr[i] = copy.getFloat()
        return arr
    }

    private fun ByteBuffer.shorts(): ShortArray {
        val copy = duplicate().order(ByteOrder.nativeOrder())
        val arr = ShortArray(copy.remaining() / 2)
        for (i in arr.indices) arr[i] = copy.getShort()
        return arr
    }

    private fun runFloat(
        processor: PjmEqualizerProcessor,
        signal: FloatArray,
        channels: Int,
    ): FloatArray {
        val input = ByteBuffer.allocateDirect(signal.size * 4).order(ByteOrder.nativeOrder())
        input.asFloatBuffer().put(signal)
        processor.queueInput(input)
        val out = processor.output.floats()
        return out
    }

    private fun sine(
        freq: Double,
        frames: Int,
        amplitude: Double = 0.5,
    ): FloatArray = FloatArray(frames) { i -> (amplitude * sin(2.0 * PI * freq * i / sampleRate)).toFloat() }

    /** 取稳态段（跳过前 4096 帧滤波器建立过程）的 RMS，换算相对输入正弦的增益 dB */
    private fun gainDb(
        inputAmp: Double,
        output: FloatArray,
        channels: Int,
        channel: Int = 0,
        skipFrames: Int = 4096,
    ): Double {
        var sum = 0.0
        var count = 0
        var frame = skipFrames
        while (frame * channels + channel < output.size) {
            val v = output[frame * channels + channel].toDouble()
            sum += v * v
            count++
            frame++
        }
        val rms = sqrt(sum / count)
        return 20.0 * log10(rms / (inputAmp / sqrt(2.0)))
    }

    @Test
    fun flatDisabledIsBitExactPassthrough16Bit() {
        setSnapshot(DoubleArray(10), enabled = false)
        val p = processorFor(C.ENCODING_PCM_16BIT)
        val input = ShortArray(1024) { i -> ((sin(2.0 * PI * 440.0 * i / sampleRate) * 20000.0).toInt()).toShort() }
        val inBuf = ByteBuffer.allocateDirect(input.size * 2).order(ByteOrder.nativeOrder())
        inBuf.asShortBuffer().put(input)
        p.queueInput(inBuf)
        assertArrayEquals("关闭时必须逐样本一致", input, p.output.shorts())
    }

    @Test
    fun bypassIsBitExactPassthroughEvenWithBoost() {
        setSnapshot(doubleArrayOf(12.0, 12.0, 12.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), enabled = true, bypass = true)
        val p = processorFor(C.ENCODING_PCM_FLOAT, channels = 1)
        val frames = 2048
        val signal = FloatArray(frames) { i -> (0.7 * sin(2.0 * PI * 62.5 * i / sampleRate)).toFloat() }
        val out = runFloat(p, signal, channels = 1)
        assertArrayEquals("旁路必须逐样本一致", signal, out, 0f)
    }

    @Test
    fun enabledButFlatWithZeroPreampIsIdentity() {
        setSnapshot(DoubleArray(10), enabled = true, preampDb = 0.0)
        val p = processorFor(C.ENCODING_PCM_FLOAT, channels = 1)
        val signal = FloatArray(1024) { i -> (0.4 * cos(2.0 * PI * 1000.0 * i / sampleRate)).toFloat() }
        val out = runFloat(p, signal, channels = 1)
        assertArrayEquals("全平且前级为 0 时不改变样本", signal, out, 1e-7f)
    }

    @Test
    fun peakBoostOfSixDbAt125HzMatchesResponse() {
        val gains = DoubleArray(10)
        gains[2] = 6.0
        setSnapshot(gains, enabled = true)
        val p = processorFor(C.ENCODING_PCM_FLOAT, channels = 1)
        val signal = sine(125.0, frames = 16384)
        val out = runFloat(p, signal, channels = 1)
        val measured = gainDb(0.5, out, channels = 1)
        // 峰值滤波器在中心频率处增益约等于设定值（±0.35 dB 留给建立过程与浮点误差）
        assertEquals("125 Hz 中心增益应接近 +6 dB", 6.0, measured, 0.35)
        // 与理论频响曲线一致（曲线画的就是实际处理）
        val predicted = EqualizerSpec.responseDb(gains, 0.0, 125.0, sampleRate.toDouble())
        assertEquals("实测与频响曲线应一致", predicted, measured, 0.35)
    }

    @Test
    fun cutAtLowBandAndBoostAtHighBandBothTakeEffect() {
        val gains = DoubleArray(10)
        gains[0] = -6.0
        gains[9] = 6.0
        setSnapshot(gains, enabled = true)
        val p = processorFor(C.ENCODING_PCM_FLOAT, channels = 1)
        val low = runFloat(p, sine(31.25, 16384), channels = 1)
        val lowGain = gainDb(0.5, low, channels = 1)
        assertEquals("31 Hz 应被衰减约 6 dB", -6.0, lowGain, 0.45)
        p.flush()
        val high = runFloat(p, sine(16000.0, 16384), channels = 1)
        val highGain = gainDb(0.5, high, channels = 1)
        assertEquals("16 kHz 应被提升约 6 dB", 6.0, highGain, 0.45)
    }

    @Test
    fun manualPreampScalesWholeOutput() {
        val gains = DoubleArray(10)
        setSnapshot(gains, preampDb = -6.0, enabled = true)
        val p = processorFor(C.ENCODING_PCM_FLOAT, channels = 1)
        val out = runFloat(p, sine(1000.0, 8192), channels = 1)
        assertEquals("手动前级 -6 dB 应整体衰减 6 dB", -6.0, gainDb(0.5, out, channels = 1), 0.05)
    }

    @Test
    fun autoHeadroomPreventsClippingForFullBoost() {
        // 十段全 +12 dB：不加余量会严重削波；打开自动余量后峰值必须留在 1.0 以内
        val gains = DoubleArray(10) { 12.0 }
        val frames = 8192
        val signal =
            FloatArray(frames * 2) { i ->
                // 白噪式确定性扫频（对数扫频）填满各频段
                val frame = i / 2
                val t = frame.toDouble() / sampleRate
                val f = 31.25 * (16000.0 / 31.25).pow(t / (frames.toDouble() / sampleRate))
                (0.8 * sin(2.0 * PI * f * t)).toFloat()
            }
        setSnapshot(gains, enabled = true, autoHeadroom = false)
        val pNoLimit = processorFor(C.ENCODING_PCM_FLOAT)
        val raw = runFloat(pNoLimit, signal, channels = 2)
        assertTrue("不启用自动余量时满增益应超过满刻度（证明确实需要余量）", raw.any { abs(it) >= 0.999f })

        pNoLimit.flush()
        setSnapshot(gains, enabled = true, autoHeadroom = true)
        val pLimited = processorFor(C.ENCODING_PCM_FLOAT)
        val limited = runFloat(pLimited, signal, channels = 2)
        val peak = limited.maxOf { abs(it).toDouble() }
        assertTrue("自动余量后输出峰值应被压在满刻度以内，实际 $peak", peak <= 1.0)
        // 自动余量不应过度压低：输出仍有足够响度
        assertTrue("自动余量后输出不应被压得几乎无声，实际峰值 $peak", peak > 0.25)
    }

    @Test
    fun autoHeadroomNeverRaisesLevelForCutOnlyCurves() {
        val gains = doubleArrayOf(-6.0, -3.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        assertEquals("全是衰减时自动余量应为 0", 0.0, EqualizerSpec.autoPreampDb(gains), 1e-9)
        assertTrue("平坦时自动余量应为 0", EqualizerSpec.autoPreampDb(DoubleArray(10)) == 0.0)
    }

    @Test
    fun autoHeadroomIsBasedOnActualCompositePeak() {
        val gains = DoubleArray(10)
        gains[5] = 6.0
        val auto = EqualizerSpec.autoPreampDb(gains)
        // 单段 +6 dB 的合成峰值就是约 +6 dB，加 0.5 dB 安全垫 → 约 -6.5 dB（而不是按简单相加的更大值）
        assertEquals("单段 +6 dB 自动余量应约为 -6.5 dB", -6.5, auto, 0.15)
    }

    @Test
    fun unsupportedEncodingIsSkippedNotCrashing() {
        val processor = PjmEqualizerProcessor()
        val out = processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_24BIT))
        assertEquals("不支持的编码应返回 NOT_SET，让管线跳过", AudioProcessor.AudioFormat.NOT_SET, out)
        assertFalse("NOT_SET 时处理器应为非激活", processor.isActive)
    }

    @Test
    fun flushClearsFilterHistorySoLoopRestartIsClean() {
        val gains = DoubleArray(10)
        gains[0] = 12.0
        setSnapshot(gains, enabled = true)
        val p = processorFor(C.ENCODING_PCM_FLOAT, channels = 1)
        // 先灌一段直流偏置建立滤波器状态，再 flush 模拟循环回绕
        val dc = FloatArray(2048) { 0.5f }
        runFloat(p, dc, channels = 1)
        p.flush()
        // flush 后第一帧输入零，输出必须为零（没有历史余振带进来）
        val silence = FloatArray(16)
        val out = runFloat(p, silence, channels = 1)
        for (v in out) assertEquals("flush 后滤波器状态应清零", 0f, v, 0f)
    }

    @Test
    fun stereoChannelsAreProcessedIndependently() {
        val gains = DoubleArray(10)
        gains[1] = 6.0
        setSnapshot(gains, enabled = true)
        val p = processorFor(C.ENCODING_PCM_FLOAT, channels = 2)
        // 左声道 62.5 Hz 正弦，右声道静音
        val frames = 8192
        val stereo = FloatArray(frames * 2)
        for (f in 0 until frames) stereo[f * 2] = (0.4 * sin(2.0 * PI * 62.5 * f / sampleRate)).toFloat()
        val out = runFloat(p, stereo, channels = 2)
        val leftGain = gainDb(0.4, out, channels = 2, channel = 0)
        assertEquals("左声道应有约 +6 dB 提升", 6.0, leftGain, 0.4)
        var rightEnergy = 0.0
        for (f in 4096 until frames) rightEnergy += out[f * 2 + 1].toDouble() * out[f * 2 + 1]
        assertEquals("右声道输入静音时输出应保持静音（声道间不串扰）", 0.0, rightEnergy, 1e-12)
    }

    @Test
    fun liveSnapshotChangeTakesEffectWithoutReconfigure() {
        val p = processorFor(C.ENCODING_PCM_FLOAT, channels = 1)
        // 先关闭透传
        setSnapshot(DoubleArray(10), enabled = false)
        val dry = runFloat(p, sine(125.0, 8192), channels = 1)
        // 8192 帧含 10.67 个周期，截取整周期外的 RMS 会有约 0.06 dB 的采样偏差，容差放到 0.1 dB
        assertEquals("关闭时 125 Hz 增益为 0 dB", 0.0, gainDb(0.5, dry, channels = 1), 0.1)
        // 不重建处理器、不重新 configure，只换运行时快照
        val gains = DoubleArray(10)
        gains[2] = 6.0
        setSnapshot(gains, enabled = true)
        p.flush()
        val wet = runFloat(p, sine(125.0, 16384), channels = 1)
        assertEquals("运行中切换快照后应立即生效", 6.0, gainDb(0.5, wet, channels = 1), 0.4)
    }

    @Test
    fun presetsAreAllValidTenBandCurves() {
        assertTrue("内建预设应有 10 条", com.dhhxfggg.pjm.domain.audio.AudioPresets.BUILTINS.size >= 10)
        for (preset in com.dhhxfggg.pjm.domain.audio.AudioPresets.BUILTINS) {
            assertEquals("${preset.id} 必须有 10 段", 10, preset.gainsDb.size)
            assertTrue("${preset.id} 必须带内建前缀", preset.id.startsWith("builtin_"))
            for (g in preset.gainsDb) assertTrue("${preset.id} 增益越界", g in -12.0..12.0)
        }
        assertEquals(
            "平坦预设必须全为 0",
            0.0,
            com.dhhxfggg.pjm.domain.audio.AudioPresets.FLAT.gainsDb
                .maxOf { abs(it) },
            0.0,
        )
    }

    @Test
    fun responseCurveIsFlatAtZeroGainAndHasExpectedShape() {
        val flat = EqualizerSpec.responseCurve(DoubleArray(10), 0.0, 48000.0, 64)
        assertEquals(64, flat.size)
        for (v in flat) assertEquals("全平曲线应处处 0 dB", 0.0, v, 1e-9)
        val gains = DoubleArray(10)
        gains[5] = 6.0
        val curve = EqualizerSpec.responseCurve(gains, 0.0, 48000.0, 480)
        val at1k = EqualizerSpec.responseDb(gains, 0.0, 1000.0, 48000.0)
        assertEquals("1 kHz 响应应为 +6 dB", 6.0, at1k, 0.05)
        assertTrue("低频端应接近 0 dB", abs(curve.first()) < 0.3)
        assertTrue("高频端应接近 0 dB", abs(curve.last()) < 0.3)
    }

    @Test
    fun clampingGuardsAgainstDirtyInput() {
        assertEquals("NaN 按 0 处理", 0.0, EqualizerSpec.clampGain(Double.NaN), 0.0)
        assertEquals("超过 +12 夹到 +12", 12.0, EqualizerSpec.clampGain(99.0), 0.0)
        assertEquals("低于 -12 夹到 -12", -12.0, EqualizerSpec.clampGain(-99.0), 0.0)
        assertEquals("手动前级上限 +12", 12.0, EqualizerSpec.clampPreamp(50.0), 0.0)
    }

    @Test
    fun outputSamplesNeverWrapAroundOn16Bit() {
        val gains = DoubleArray(10) { 12.0 }
        setSnapshot(gains, enabled = true, autoHeadroom = false)
        val p = processorFor(C.ENCODING_PCM_16BIT)
        val frames = 4096
        val input = ShortArray(frames) { i -> ((sin(2.0 * PI * 125.0 * i / sampleRate) * 30000.0).toInt()).toShort() }
        val inBuf = ByteBuffer.allocateDirect(input.size * 2).order(ByteOrder.nativeOrder())
        inBuf.asShortBuffer().put(input)
        p.queueInput(inBuf)
        val out = p.output.shorts()
        assertEquals(frames, out.size)
        // 即使未开自动余量，输出也只能在 16 位范围内饱和夹取，绝不能整数回绕（正峰变负峰）
        for (v in out) assertTrue("样本必须在 16 位有符号范围内", v >= Short.MIN_VALUE && v <= Short.MAX_VALUE)
        val firstHalfPeak = out.take(frames / 2).maxOf { abs(it.toInt()) }
        val secondHalfPeak = out.drop(frames / 2).maxOf { abs(it.toInt()) }
        assertTrue("饱和后两侧峰值都应接近满刻度，而不是回绕成小值", firstHalfPeak > 30000 && secondHalfPeak > 30000)
    }
}
