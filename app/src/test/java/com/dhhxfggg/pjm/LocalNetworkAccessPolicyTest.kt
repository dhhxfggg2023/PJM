package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.LocalNetworkAccessPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S18b 本地网络权限（Local Network Protections）前置适配：纯 JVM 规则测试。
 *
 * 官方规则（developer.android.com/privacy-and-security/local-network-permission）：
 * - targetSdk >= 37（Android 17）且设备为 Android 17+：必须在清单声明并在运行时申请
 *   ACCESS_LOCAL_NETWORK，否则访问局域网（RFC1918/CGNAT/链路本地/组播/广播/.local）会被阻断；
 * - targetSdk <= 36：由系统通过 INTERNET 隐式授予本地网络访问，官方明确要求**不要**
 *   在清单声明或运行时申请 ACCESS_LOCAL_NETWORK；
 * - 设备低于 Android 17 时该权限不存在，无需申请。
 */
class LocalNetworkAccessPolicyTest {
    private val rootDir: File by lazy {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("repo root not found")
    }

    private fun appTargetSdk(): Int {
        val build = File(rootDir, "app/build.gradle.kts").readText(Charsets.UTF_8)
        val raw = Regex("(?m)^\\s*targetSdk\\s*=\\s*(\\d+)").find(build)?.groupValues?.get(1)
        return raw?.toInt() ?: error("app/build.gradle.kts 缺少 targetSdk")
    }

    @Test
    fun targetSdkBelow37MustNotDeclareOrRequestPermission() {
        assertFalse(LocalNetworkAccessPolicy.shouldDeclarePermission(36))
        assertFalse("targetSdk 36 运行在 Android 17 设备上也只走隐式授权", LocalNetworkAccessPolicy.requiresRuntimeRequest(targetSdk = 36, deviceSdk = 37))
        assertFalse(LocalNetworkAccessPolicy.requiresRuntimeRequest(targetSdk = 35, deviceSdk = 37))
        assertTrue("targetSdk < 37 通过 INTERNET 隐式获得本地网络访问", LocalNetworkAccessPolicy.hasImplicitGrantViaInternet(36))
        assertTrue(LocalNetworkAccessPolicy.hasImplicitGrantViaInternet(35))
    }

    @Test
    fun targetSdk37OnAndroid17RequiresRuntimeRequest() {
        assertTrue(LocalNetworkAccessPolicy.shouldDeclarePermission(37))
        assertTrue(LocalNetworkAccessPolicy.shouldDeclarePermission(38))
        assertTrue(LocalNetworkAccessPolicy.requiresRuntimeRequest(targetSdk = 37, deviceSdk = 37))
        assertTrue(LocalNetworkAccessPolicy.requiresRuntimeRequest(targetSdk = 38, deviceSdk = 38))
        assertFalse("隐式授权仅属于 targetSdk < 37", LocalNetworkAccessPolicy.hasImplicitGrantViaInternet(37))
    }

    @Test
    fun android16DeviceHasNoLocalNetworkRuntimePermissionEvenForTarget37() {
        // 权限与强制拦截从 Android 17 才开始；Android 16 上即使 targetSdk 37 也不存在该运行时权限
        assertFalse(LocalNetworkAccessPolicy.requiresRuntimeRequest(targetSdk = 37, deviceSdk = 36))
        assertFalse(LocalNetworkAccessPolicy.requiresRuntimeRequest(targetSdk = 37, deviceSdk = 34))
        assertFalse(LocalNetworkAccessPolicy.requiresRuntimeRequest(targetSdk = 36, deviceSdk = 36))
    }

    @Test
    fun runtimeRequestPermissionListOnlyAppearsWhenTargetSdk37OnAndroid17() {
        assertEquals(0, LocalNetworkAccessPolicy.runtimeRequestPermissions(targetSdk = 36, deviceSdk = 37).size)
        assertEquals(0, LocalNetworkAccessPolicy.runtimeRequestPermissions(targetSdk = 36, deviceSdk = 36).size)
        assertEquals(0, LocalNetworkAccessPolicy.runtimeRequestPermissions(targetSdk = 37, deviceSdk = 36).size)
        val upcoming = LocalNetworkAccessPolicy.runtimeRequestPermissions(targetSdk = 37, deviceSdk = 37)
        assertEquals(1, upcoming.size)
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", upcoming[0])
    }

    @Test
    fun currentAppTargetDoesNotNeedLocalNetworkRuntimePermissionYet() {
        val target = appTargetSdk()
        assertFalse("PJM 当前 targetSdk=$target 不应声明 ACCESS_LOCAL_NETWORK", LocalNetworkAccessPolicy.shouldDeclarePermission(target))
        assertFalse("PJM 当前 targetSdk=$target 即使在 Android 17 设备上也无需运行时申请", LocalNetworkAccessPolicy.requiresRuntimeRequest(target, deviceSdk = 37))
        assertTrue("PJM 当前由 INTERNET 隐式获得本地网络访问（虽然业务只绑回环）", LocalNetworkAccessPolicy.hasImplicitGrantViaInternet(target))
    }
}
