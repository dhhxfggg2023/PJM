package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.media.audiofx.Equalizer

/**
 * 全局音频设置：5 段均衡器 + 应用内音量。
 *
 * 存储用 SharedPreferences 而非 DataStore：读取点分散在播放组件里，部分不在协程上下文，
 * 同步读取更直接，且这里只有几个数值。
 *
 * 均衡器挂在全局输出（audio session 0），作用于整个媒体输出、与 ExoPlayer 的 session 解耦，
 * 因此后台播放、视频与发现页共用同一份设置。
 */
object AudioSettings {
    private const val TAG = "AudioSettings"
    private const val FILE = "pjm_audio"
    private const val KEY_ENABLED = "eq_enabled"
    private const val KEY_VOLUME = "app_volume"
    private const val BAND_COUNT = 5

    /** 界面展示的 5 个频段中心频率（Hz）；应用时映射到设备上最近的分带 */
    val BAND_FREQS = intArrayOf(60, 230, 910, 3600, 14000)
    val BAND_LABELS = arrayOf("60Hz", "230Hz", "910Hz", "3.6kHz", "14kHz")

    private var equalizer: Equalizer? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 均衡器是否启用 */
    fun isEqualizerEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    /** 开关均衡器，并立即把设置应用到系统效果 */
    fun setEqualizerEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        applyEqualizer(context)
    }

    /** 应用内音量，取值 0..1，不改动系统音量 */
    fun appVolume(context: Context): Float = prefs(context).getFloat(KEY_VOLUME, 1f).coerceIn(0f, 1f)

    /** 设置应用内音量，越界值会被夹到 0..1 */
    fun setAppVolume(
        context: Context,
        volume: Float,
    ) {
        prefs(context).edit().putFloat(KEY_VOLUME, volume.coerceIn(0f, 1f)).apply()
    }

    /** 单个频段的增益，单位 dB，取值 -12..12 */
    fun bandGainDb(
        context: Context,
        index: Int,
    ): Float = prefs(context).getFloat("band_" + index, 0f).coerceIn(-12f, 12f)

    /** 设置单个频段增益，并立即重新应用均衡器 */
    fun setBandGainDb(
        context: Context,
        index: Int,
        db: Float,
    ) {
        prefs(context).edit().putFloat("band_" + index, db.coerceIn(-12f, 12f)).apply()
        applyEqualizer(context)
    }

    /**
     * 把设置应用到系统均衡器。
     *
     * 设备不支持或效果被占用时只记日志，不得中断播放。
     * 同步方法：全局只有一个 Equalizer 实例，并发调用必须串行。
     */
    @Synchronized
    fun applyEqualizer(context: Context) {
        runCatching {
            if (!isEqualizerEnabled(context)) {
                equalizer?.release()
                equalizer = null
                return
            }
            val effect = equalizer ?: Equalizer(0, 0).also { equalizer = it }
            effect.enabled = true
            val levels = effect.bandLevelRange // [min, max] in millibels
            val bandCount = effect.numberOfBands.toInt()
            for (uiBand in 0 until BAND_COUNT) {
                val targetFreq = BAND_FREQS[uiBand] * 1000
                var bestBand = 0
                var bestDistance = Long.MAX_VALUE
                for (band in 0 until bandCount) {
                    val range = effect.getBandFreqRange(band.toShort())
                    if (range != null && range.size >= 2) {
                        val center = (range[0].toLong() + range[1]) / 2
                        val distance = kotlin.math.abs(center - targetFreq)
                        if (distance < bestDistance) {
                            bestDistance = distance
                            bestBand = band
                        }
                    }
                }
                val millibels = (bandGainDb(context, uiBand) * 100).toInt().toShort()
                effect.setBandLevel(bestBand.toShort(), millibels.coerceIn(levels[0], levels[1]))
            }
        }.onFailure { e ->
            PjmLogger.w(TAG, "应用均衡器失败: " + e.message)
        }
    }

    /** 播放器创建时把「应用内音量」用上 */
    fun applyVolume(
        context: Context,
        setVolume: (Float) -> Unit,
    ) {
        setVolume(appVolume(context))
    }
}
