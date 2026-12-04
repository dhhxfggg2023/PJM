package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.MediaSessionTrust
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 媒体会话控制方的可信判定（#1）。
 *
 * AudioPlaybackService 是 exported 的 MediaSessionService（Media3 要求这样才能被
 * SystemUI / 蓝牙 / 车机发现），设备上任意应用都能 bind 它、读到
 * `PlaybackState.metadata`（资源柜里的真实显示名与封面），还能下发播放控制。
 *
 * 取舍：只服务「自己的包名」与「Media3 判定为系统可信的控制方」。
 */
class F8MediaSessionTrustTest {
    private val own = "com.dhhxfggg.pjm"

    @Test
    fun ownPackageIsAlwaysTrusted() {
        assertTrue(
            MediaSessionTrust.isTrustedController(
                packageName = own,
                systemTrusted = false,
                ownPackage = own,
            ),
        )
    }

    @Test
    fun systemTrustedControllerIsAllowed() {
        // SystemUI / 蓝牙 / 车机：Media3 自己校验了包名与签名
        assertTrue(
            MediaSessionTrust.isTrustedController(
                packageName = "com.android.systemui",
                systemTrusted = true,
                ownPackage = own,
            ),
        )
    }

    @Test
    fun foreignAppIsRejected() {
        assertFalse(
            "第三方应用不得拿到会话（否则能读 metadata、能下发播放控制）",
            MediaSessionTrust.isTrustedController(
                packageName = "com.example.spy",
                systemTrusted = false,
                ownPackage = own,
            ),
        )
    }

    @Test
    fun foreignAppClaimingTrustWithoutSystemTrustIsRejected() {
        assertFalse(
            MediaSessionTrust.isTrustedController(
                packageName = "com.example.spy",
                systemTrusted = false,
                ownPackage = own,
            ),
        )
    }

    @Test
    fun blankPackageNameIsRejected() {
        assertFalse(
            MediaSessionTrust.isTrustedController(
                packageName = null,
                systemTrusted = false,
                ownPackage = own,
            ),
        )
        assertFalse(
            MediaSessionTrust.isTrustedController(
                packageName = "",
                systemTrusted = false,
                ownPackage = own,
            ),
        )
    }

    @Test
    fun systemTrustedBlankPackageIsAllowed() {
        // Media3 判定可信时包名可能为空（例如系统媒体按钮代理），
        // 这种情况下必须以 Media3 的判定为准，否则锁屏与车机会连不上。
        assertTrue(
            MediaSessionTrust.isTrustedController(
                packageName = null,
                systemTrusted = true,
                ownPackage = own,
            ),
        )
    }
}
