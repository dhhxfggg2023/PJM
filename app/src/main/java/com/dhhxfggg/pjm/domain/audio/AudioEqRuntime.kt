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
    val scope: AudioEffectScope = AudioEffectScope.PJM_ONLY,
) {
    /** 任一高级音效处于非中性状态（低音有增益 / 限幅开启 / 声道偏离居中） */
    val hasActiveTuning: Boolean get() = AudioTuningSpec.hasActiveTuning(bassBoostDb, limiterEnabled, balance)

    /**
     * 是否整段逐字节透传：旁路对比时一定透传；否则只有均衡关闭且没有任何高级音效时才透传。
     * 高级音效独立于均衡开关：关掉均衡不会连带关掉低音调谐/限幅/平衡。
     */
    val passthrough: Boolean get() = bypass || (!enabled && !hasActiveTuning)

    /**
     * 全局系统链已实际接管均衡与低音时（scope=ALL_APPS 且系统效果挂载成功），
     * PJM 内处理器必须跳过均衡与低音，避免同一份处理叠加两次。
     * 系统效果挂载失败时本值为 false，PJM 内处理器继续正常处理，绝不丢音效。
     * 限幅器与声道平衡没有可移植的系统接口，始终由 PJM 内处理器执行。
     */
    val globalHandlesEqAndBass: Boolean get() = scope == AudioEffectScope.ALL_APPS && AudioEqRuntime.globalActive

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

    /** 系统音效链（session 0）当前是否成功挂载；由 AudioSettings 在发布快照后更新 */
    @Volatile
    var globalActive: Boolean = false
}
