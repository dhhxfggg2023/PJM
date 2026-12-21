package com.dhhxfggg.pjm.domain.audio

/**
 * 一次音效处理的完整参数快照（不可变，音频线程只读）。
 *
 * [bypass] 只用于界面上的 A/B 临时对比：不落盘，松开即恢复。
 * 均衡（enabled / gainsDb / preampDb / autoHeadroom）、低音调谐、限幅器与声道平衡
 * 共用这一份快照：任一参数变化都会生成新实例，处理器在下一个缓冲区读到。
 */
class AudioEqSnapshot(
    val enabled: Boolean,
    val gainsDb: DoubleArray,
    val preampDb: Double,
    val autoHeadroom: Boolean,
    val bypass: Boolean = false,
    val bassBoostDb: Double = 0.0,
    val bassFreqHz: Double = AudioTuningSpec.BASS_DEFAULT_FREQ_HZ,
    val limiterEnabled: Boolean = false,
    val limiterThresholdDb: Double = AudioTuningSpec.LIMITER_THRESHOLD_DEFAULT_DB,
    val limiterReleaseMs: Double = AudioTuningSpec.LIMITER_RELEASE_DEFAULT_MS,
    val balance: Double = 0.0,
) {
    /** 旁路或未开启时为 true：处理器直接透传，不做任何浮点运算 */
    val passthrough: Boolean get() = !enabled || bypass

    companion object {
        /** 默认：关闭、全平、无手动前级、无低音/限幅/平衡处理 */
        val DEFAULT =
            AudioEqSnapshot(
                enabled = false,
                gainsDb = DoubleArray(EqualizerSpec.BAND_COUNT),
                preampDb = 0.0,
                autoHeadroom = true,
            )
    }
}

/**
 * 进程内当前生效的音效快照。
 *
 * 唯一写入方是设置仓库（AudioSettings）：改完持久化后立即更新这里，
 * 所有正在播放的处理器在下一个音频缓冲区就会读到新参数 —— 不需要重建播放器。
 */
object AudioEqRuntime {
    @Volatile
    var snapshot: AudioEqSnapshot = AudioEqSnapshot.DEFAULT
}
