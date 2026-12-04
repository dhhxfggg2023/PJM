package com.dhhxfggg.pjm

import android.content.ComponentName
import android.content.Context
import androidx.media3.session.legacy.MediaSessionManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.service.AudioPlaybackService
import com.dhhxfggg.pjm.domain.service.MediaSessionTrust
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 媒体会话「只服务可信控制方」的真机验证（#1）。
 *
 * 背景：`AudioPlaybackService` 是 exported 的（Media3 要求这样才能被
 * SystemUI / 蓝牙 / 车机发现），所以设备上任意应用都能 bind 它、
 * 读到 `PlaybackState.metadata`（资源柜里的真实显示名与封面）。
 * 现在 `onGetSession` 只放行「自己的包名」或「Media3 判定为系统可信的控制方」。
 *
 * 这个测试要回答两个问题：
 *  1. **系统媒体控件还能不能连上？** —— 连不上就等于把锁屏/蓝牙/车机全废了。
 *  2. **普通应用是不是真的被挡住了？** —— 挡不住就等于没修。
 *
 * 关键：信任判定**不自己重写一遍**，而是直接调 Media3 自己的
 * `MediaSessionManager.isTrustedForMediaControl` ——
 * 否则就成了「我们写一套信任逻辑，再用它验证我们自己」的循环论证。
 *
 * Media3 1.11.1 的判定依据（反编译 media3-session 得到）：
 *  - uid == 1000（system）或 uid == 自己的 uid → 信任；
 *  - 否则看对方是否持有 `STATUS_BAR_SERVICE` / `MEDIA_CONTENT_CONTROL`，
 *    或是否为通知监听器。
 */
@RunWith(AndroidJUnit4::class)
class MediaSessionTrustDeviceTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    /**
     * 找出 SystemUI 的真实 uid。
     *
     * 不能假设 SystemUI 跑在 uid 1000（system）下：模拟器上它是独立 uid
     * （实测 10168）。必须按包名反查真实 uid，
     * 否则传给 Media3 的判定就是错的（uid 不对 → 判定结果不对）。
     */
    private fun systemUiPackageAndUid(): Pair<String, Int>? {
        val pkg = "com.android.systemui"
        val uid =
            runCatching {
                val info = context.packageManager.getApplicationInfo(pkg, 0)
                info.uid
            }.getOrNull() ?: return null
        return pkg to uid
    }

    /** Media3 自己的信任判定（与 PJM 门槛用的是同一套） */
    private fun media3Trusts(
        packageName: String,
        uid: Int,
    ): Boolean {
        val manager = MediaSessionManager.getSessionManager(context)
        // 注意参数顺序是 (packageName, **pid**, **uid**) ——
        // 传反的话 uid 会变成 -1，判定必然为 false（实测踩过这个坑）。
        // pid 传 UNKNOWN_PID：Media3 在 pid 未知时改用
        // PackageManager.checkPermission(perm, packageName) 判权限。
        val info =
            MediaSessionManager.RemoteUserInfo(
                packageName,
                MediaSessionManager.RemoteUserInfo.UNKNOWN_PID,
                uid,
            )
        return manager.isTrustedForMediaControl(info)
    }

    /**
     * 系统媒体控件（SystemUI）必须仍被判为可信 —— 这是「不误伤」的关键。
     */
    @Test
    fun systemUiIsTrustedByMedia3() {
        val found = systemUiPackageAndUid()
        assumeTrue("本机没有 SystemUI 包，跳过", found != null)
        val (systemUiPackage, systemUiUid) = found!!

        val trusted = media3Trusts(systemUiPackage, systemUiUid)
        assertTrue(
            "SystemUI 必须被 Media3 判为可信控制方 —— 否则 PJM 的门槛会误伤锁屏/系统媒体控件",
            trusted,
        )
    }

    /**
     * PJM 的门槛对 SystemUI 必须放行（把 Media3 的判定喂进去）。
     */
    @Test
    fun pjmGateLetsSystemUiThrough() {
        val found = systemUiPackageAndUid()
        assumeTrue("本机没有 SystemUI 包，跳过", found != null)
        val (systemUiPackage, systemUiUid) = found!!

        val systemTrusted = media3Trusts(systemUiPackage, systemUiUid)
        assertTrue(
            "PJM 的门槛必须放行 SystemUI（否则锁屏媒体控件失效）",
            MediaSessionTrust.isTrustedController(
                packageName = systemUiPackage,
                systemTrusted = systemTrusted,
                ownPackage = context.packageName,
            ),
        )
    }

    /**
     * 普通应用：Media3 判为不可信 → PJM 的门槛必须拒绝。
     *
     * 这正是 #1 要防的「任意应用读走资源柜里的真实文件名与封面」。
     */
    @Test
    fun pjmGateRejectsOrdinaryApp() {
        // 用一个真实存在但没有系统权限的第三方包名。
        // 模拟器上用系统自带的普通应用（media provider 之外的）来试探最贴近真实。
        val candidates =
            listOf(
                "com.google.android.providers.media.module",
                "com.android.chrome",
                "com.android.settings",
            )
        val ordinary =
            candidates.firstOrNull { pkg ->
                runCatching {
                    context.packageManager.getApplicationInfo(pkg, 0)
                }.isSuccess
            }
        assumeTrue("模拟器上找不到可试探的普通应用，跳过", ordinary != null)
        val ordinaryPackage = ordinary!!

        val systemTrusted = media3Trusts(ordinaryPackage, context.packageManager.getApplicationInfo(ordinaryPackage, 0).uid)
        // 这个应用不该被 Media3 判为可信
        assertFalse(
            "普通应用 $ordinaryPackage 不应被 Media3 判为可信（前提检查）",
            systemTrusted,
        )
        assertFalse(
            "PJM 的门槛必须拒绝普通应用 $ordinaryPackage",
            MediaSessionTrust.isTrustedController(
                packageName = ordinaryPackage,
                systemTrusted = systemTrusted,
                ownPackage = context.packageName,
            ),
        )
    }

    @Test
    fun ownPackageIsAlwaysTrusted() {
        assertTrue(
            MediaSessionTrust.isTrustedController(
                packageName = context.packageName,
                systemTrusted = false,
                ownPackage = context.packageName,
            ),
        )
    }

    @Test
    fun blankPackageNameIsRejected() {
        // 拿不到包名时不能默认放行（默认放行等于把门槛变成形同虚设）
        assertFalse(
            MediaSessionTrust.isTrustedController(
                packageName = null,
                systemTrusted = false,
                ownPackage = context.packageName,
            ),
        )
        assertFalse(
            MediaSessionTrust.isTrustedController(
                packageName = "   ",
                systemTrusted = false,
                ownPackage = context.packageName,
            ),
        )
    }

    @Test
    fun serviceIsDiscoverableBySystemMediaControls() {
        // 服务必须仍然对系统可见（exported + 正确的 intent-filter），
        // 否则系统媒体控件根本找不到它 —— 门槛再严也不能把功能整个废掉。
        val component = ComponentName(context, AudioPlaybackService::class.java)
        val info = context.packageManager.getServiceInfo(component, 0)
        assertNotNull("服务必须已注册", info)
        assertTrue("服务必须 exported（Media3 要求这样才能被 SystemUI/蓝牙/车机发现）", info.exported)
    }
}
