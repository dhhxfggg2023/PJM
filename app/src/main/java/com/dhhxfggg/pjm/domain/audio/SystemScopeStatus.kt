package com.dhhxfggg.pjm.domain.audio

/**
 * 系统全局音效链的展示状态：由设置（范围、旁路、均衡开关、低音增益）与系统挂载结果共同决定。
 *
 * 界面状态文案与 [com.dhhxfggg.pjm.domain.util.AudioSettings] 的挂载判定共用这一口径，
 * 避免「旁路期间系统链已释放、界面仍显示已挂载」或「只是低音开启、界面却说总开关关闭」这类错位。
 */
enum class SystemScopeStatus {
    /** 仅 PJM 内播放：不涉及系统链 */
    IN_APP,

    /** 所有应用且系统链已实际挂载 */
    ATTACHED,

    /** 所有应用但旁路对比中，系统链已临时释放，结束后自动恢复 */
    PAUSED_BY_BYPASS,

    /** 所有应用但均衡与低音都未要求系统链（未挂载且并非失败） */
    IDLE,

    /** 所有应用且需要系统链，但设备挂载失败，已退回 PJM 内处理 */
    UNSUPPORTED,
}

/** 当前设置是否需要系统全局链（均衡开启或低音增益大于 0；旁路期间两者都暂停）。 */
fun systemChainWanted(
    eqEnabled: Boolean,
    bassGainDb: Double,
    bypassing: Boolean,
): Boolean = !bypassing && (eqEnabled || AudioTuningSpec.clampBassGain(bassGainDb) > 0.0)

/**
 * 解析生效范围的展示状态。
 *
 * @param attached 系统链当前是否实际挂载（[AudioEqRuntime.globalActive]）
 * @param eqEnabled 均衡总开关
 * @param bassGainDb 低音调谐增益（0 表示关闭）
 * @param bypassing 是否处于旁路对比
 */
fun systemScopeStatus(
    scope: AudioEffectScope,
    attached: Boolean,
    eqEnabled: Boolean,
    bassGainDb: Double,
    bypassing: Boolean,
): SystemScopeStatus {
    if (scope != AudioEffectScope.ALL_APPS) return SystemScopeStatus.IN_APP
    val wanted = systemChainWanted(eqEnabled, bassGainDb, bypassing = false)
    if (bypassing) {
        return if (wanted) SystemScopeStatus.PAUSED_BY_BYPASS else SystemScopeStatus.IDLE
    }
    if (attached) return SystemScopeStatus.ATTACHED
    return if (wanted) SystemScopeStatus.UNSUPPORTED else SystemScopeStatus.IDLE
}
