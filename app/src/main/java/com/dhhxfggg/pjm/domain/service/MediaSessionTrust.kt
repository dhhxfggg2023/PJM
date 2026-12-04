package com.dhhxfggg.pjm.domain.service

/**
 * 媒体会话控制方的可信判定（纯函数，不依赖 Android，可直接单测）。
 *
 * 背景（#1）：`AudioPlaybackService` 是 exported 的 MediaSessionService，
 * 设备上任意应用都能 bind 它、读到 `PlaybackState.metadata`
 * （资源柜里的**真实显示名**与封面），还能下发播放控制。
 * 但 Media3 要求 exported=true 才能被 SystemUI / 蓝牙 / 车机发现 —— 不能简单改 false。
 *
 * 这里采用「只服务可信控制方」的取舍：
 *  - 自己的包名（本应用的界面）—— 永远可信；
 *  - 系统组件（SystemUI、蓝牙、车机）—— 通过 `controllerInfo.isTrusted` 判定。
 *    Media3 自己会校验包名与签名；它认可的才认。
 *
 * 不可信的控制方拿不到 session，也就读不到 metadata、也发不出播放命令。
 */
object MediaSessionTrust {
    /**
     * 判断某个控制方是否可信。
     *
     * @param packageName 控制方包名（`MediaSession.ControllerInfo.getPackageName()`）
     * @param systemTrusted Media3 自己的可信判定（`ControllerInfo.isTrusted()`：
     *   包名在系统白名单内、且签名一致时为 true）
     * @param ownPackage 本应用自己的包名
     */
    fun isTrustedController(
        packageName: String?,
        systemTrusted: Boolean,
        ownPackage: String,
    ): Boolean {
        // 自己：界面上用 MediaController 连的就是自己
        if (!packageName.isNullOrBlank() && packageName == ownPackage) return true
        // 系统组件：Media3 已校验包名与签名
        return systemTrusted
    }
}
