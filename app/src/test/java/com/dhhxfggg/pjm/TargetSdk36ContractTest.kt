package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.screen.FullscreenOrientationPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S18 Android 16（targetSdk 36）契约：
 * - targetSdk 升到 36；
 * - sw≥600dp 设备会忽略方向限制，全屏媒体入口必须统一走 [FullscreenOrientationPolicy]，
 *   仅紧凑屏请求横屏，大屏保持自适应方向；
 * - targetSdk < 37 时不得声明 ACCESS_LOCAL_NETWORK / NEARBY_WIFI_DEVICES（官方明确要求），
 *   也不得用临时兼容属性退出大屏/edge-to-edge 适配。
 */
class TargetSdk36ContractTest {
    private val rootDir: File by lazy {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("repo root not found")
    }

    private val appBuild: String by lazy { File(rootDir, "app/build.gradle.kts").readText(Charsets.UTF_8) }
    private val manifest: String by lazy { File(rootDir, "app/src/main/AndroidManifest.xml").readText(Charsets.UTF_8) }

    private fun readMain(rel: String): String = File(rootDir, "app/src/main/java/com/dhhxfggg/pjm/$rel").readText(Charsets.UTF_8)

    private fun withoutComments(text: String): String =
        text
            .lineSequence()
            .filter {
                val t = it.trim()
                !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*")
            }.joinToString("\n")

    private fun withoutXmlComments(text: String): String = text.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

    private fun parsedTargetSdk(): Int {
        val raw = Regex("(?m)^\\s*targetSdk\\s*=\\s*(\\d+)").find(appBuild)?.groupValues?.get(1)
        return raw?.toInt() ?: error("app/build.gradle.kts 缺少 targetSdk")
    }

    private fun declaredPermissions(): Set<String> =
        Regex("<uses-permission[^>]*android:name=\"([^\"]+)\"")
            .findAll(withoutXmlComments(manifest))
            .map { it.groupValues[1] }
            .toSet()

    @Test
    fun appTargetsAndroid16() {
        assertEquals("targetSdk 应升到 Android 16（API 36）", 36, parsedTargetSdk())
    }

    @Test
    fun fullscreenMediaEntriesRouteThroughSingleOrientationPolicy() {
        val effect = withoutComments(readMain("ui/screen/MediaFullscreenEffect.kt"))
        assertTrue("全屏媒体副作用必须走 FullscreenOrientationPolicy 判定", effect.contains("FullscreenOrientationPolicy.shouldLockLandscape"))
        assertTrue("策略必须声明 sw600dp 大屏阈值", FullscreenOrientationPolicy.LARGE_SCREEN_MIN_WIDTH_DP == 600)
        val screens =
            mapOf(
                "DiscoveryScreen.kt" to readMain("ui/screen/discovery/DiscoveryScreen.kt"),
                "MediaImageVideoViewers.kt" to readMain("ui/screen/MediaImageVideoViewers.kt"),
            )
        for ((name, raw) in screens) {
            val source = withoutComments(raw)
            assertTrue("$name 必须调用统一全屏媒体副作用 MediaFullscreenEffect", source.contains("MediaFullscreenEffect("))
            assertFalse("$name 不得绕过策略直接写 requestedOrientation", source.contains("requestedOrientation"))
            assertFalse("$name 不得直接硬编码横屏常量", source.contains("SCREEN_ORIENTATION_LANDSCAPE") || source.contains("SCREEN_ORIENTATION_SENSOR_LANDSCAPE"))
        }
    }

    @Test
    fun manifestDoesNotPredeclareLocalNetworkPermissionsWhileTargetSdkBelow37() {
        val target = parsedTargetSdk()
        assertTrue("本契约仅在 targetSdk < 37 阶段成立", target < 37)
        val declared = declaredPermissions()
        assertFalse(
            "targetSdk < 37 时系统通过 INTERNET 隐式授予本地网络访问，官方要求不要在 manifest 声明 ACCESS_LOCAL_NETWORK",
            "android.permission.ACCESS_LOCAL_NETWORK" in declared,
        )
        assertFalse(
            "PJM 传输只绑回环、不使用局域网；不得提前声明 NEARBY_WIFI_DEVICES 触发权限分组",
            "android.permission.NEARBY_WIFI_DEVICES" in declared,
        )
        assertTrue("必须保留 INTERNET（隐式本地网络授权的载体）", "android.permission.INTERNET" in declared)
    }

    @Test
    fun manifestDoesNotUseBlanketCompatibilityOptOuts() {
        val m = withoutXmlComments(manifest)
        assertFalse(
            "不得用 PROPERTY_COMPAT_ALLOW_RESTRICTED_RESIZABILITY 整应用退出 Android 16 大屏自适应",
            m.contains("PROPERTY_COMPAT_ALLOW_RESTRICTED_RESIZABILITY"),
        )
        assertFalse("不得用 windowOptOutEdgeToEdgeEnforcement 回退 edge-to-edge", m.contains("windowOptOutEdgeToEdgeEnforcement"))
    }

    @Test
    fun fullscreenOrientationPolicyLocksOnlyCompactScreens() {
        // sw≥600dp（平板/折叠展开/桌面）系统忽略方向限制：策略也不请求锁定，保持自适应
        assertFalse(FullscreenOrientationPolicy.shouldLockLandscape(600))
        assertFalse(FullscreenOrientationPolicy.shouldLockLandscape(720))
        assertFalse(FullscreenOrientationPolicy.shouldLockLandscape(840))
        // 紧凑屏（手机竖屏）保留横向沉浸观看
        assertTrue(FullscreenOrientationPolicy.shouldLockLandscape(411))
        assertTrue(FullscreenOrientationPolicy.shouldLockLandscape(599))
        // 未知/异常宽度不锁屏（保守，避免 Android 16 大屏上方向限制被忽略后留下无效请求）
        assertFalse(FullscreenOrientationPolicy.shouldLockLandscape(0))
        assertFalse(FullscreenOrientationPolicy.shouldLockLandscape(-1))
    }
}
