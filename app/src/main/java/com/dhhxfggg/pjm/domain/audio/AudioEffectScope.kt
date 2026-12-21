package com.dhhxfggg.pjm.domain.audio

/**
 * 音效生效范围。
 *
 * - [PJM_ONLY]：只在 PJM 内播放生效（自研 DSP 挂在每个播放器的 AudioProcessor 上）；
 * - [ALL_APPS]：额外把均衡与低音调谐应用到系统媒体输出（session 0），覆盖其它应用。
 *   全局链依赖设备厂商的 Android AudioEffect 实现，设备不支持时自动退回 [PJM_ONLY]。
 */
enum class AudioEffectScope {
    PJM_ONLY,
    ALL_APPS,
}
