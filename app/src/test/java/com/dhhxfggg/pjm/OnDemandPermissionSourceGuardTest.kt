package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.LocalNetworkAccessPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 按需权限源码契约守卫（纯 JVM，随每次 gate4 运行）。
 *
 * 防止回归：以后有人再加「启动必须给权限」「进页面自动弹电池/全盘权限」
 * 这类打断用户的代码时，单测直接变红。
 */
class OnDemandPermissionSourceGuardTest {
    private val pkgRoot = File("src/main/java/com/dhhxfggg/pjm")

    private fun read(rel: String): String = File(pkgRoot, rel).readText(Charsets.UTF_8)

    private fun withoutComments(text: String): String =
        text
            .lineSequence()
            .filter {
                val t = it.trim()
                !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*")
            }.joinToString("\n")

    @Test
    fun mainActivityHasNoStartupPermissionGateOrAutoRedirect() {
        val activity = withoutComments(read("MainActivity.kt"))
        val root = withoutComments(read("MainActivityRoot.kt"))
        assertFalse("MainActivity 不得持有首启跳过标志 permissionBypassed", activity.contains("permissionBypassed"))
        assertFalse("MainActivity 不得再记录 auto_prompted_all_files_access 自动跳设置", activity.contains("auto_prompted_all_files_access") || activity.contains("KEY_PERMISSION_AUTO_PROMPTED"))
        assertFalse("MainActivity 不得在启动时调用 RequestMultiplePermissions 自动弹存储权限", activity.contains("RequestMultiplePermissions()"))
        assertFalse("MainActivityRoot 不得再把 PermissionScreen 当首启门卫拦截整棵 AppNavHost", root.contains("PermissionScreen("))
    }

    @Test
    fun takeoverDoesNotAutoRequestBatteryOptimizationOnPageOpenOrFirstAdd() {
        val settings = withoutComments(read("ui/screen/TakeoverSettings.kt"))
        val vm = withoutComments(read("ui/viewmodel/TakeoverViewModel.kt"))
        assertFalse("添加接管应用不得在 ViewModel 自动弹电池优化系统框", vm.contains("TakeoverBackgroundPermission.request"))
        assertFalse("进入接管设置页不得自动弹电池优化系统框", settings.contains("TakeoverBackgroundPermission.request(context)"))
    }

    @Test
    fun takeoverNotificationsAreOnlyShownWhenTakeoverIsActive() {
        val engine = withoutComments(read("domain/service/TakeoverNotifications.kt"))
        // 受限提示必须受「接管总开关开启且列表非空」约束，不能因为没全盘权限就给普通用户弹提示
        assertTrue("TakeoverScanEngine 受限提示必须结合 TakeoverPrefs.isEnabled 判断", engine.contains("TakeoverPrefs.isEnabled(context)"))
    }

    @Test
    fun folderPickerSeparatesAllFilesCallbackAndNeverConfirmsUngrantedPath() {
        val browser = withoutComments(read("ui/component/PjmFileBrowser.kt"))
        assertTrue("目录选择器须提供独立的 onRequestAllFilesAccess 回调，不能错接到 SAF", browser.contains("onRequestAllFilesAccess"))
        assertTrue("目录选择器必须用纯判定函数决定是否允许确认选中目录", browser.contains("canConfirmFolderSelection"))
    }

    @Test
    fun localNetworkPermissionIsNotRequestedBeforeTargetSdk37() {
        // targetSdk < 37：官方要求不要在清单声明或运行时申请 ACCESS_LOCAL_NETWORK；
        // PJM 也没有 NEARBY_WIFI_DEVICES 的合法无线发现/点对点用途。全源码不得出现请求或权限字符串。
        val forbidden = listOf("ACCESS_LOCAL_NETWORK", "NEARBY_WIFI_DEVICES", "RESTRICT_LOCAL_NETWORK")
        val mainRoot = File("src/main")
        val hits = mutableListOf<String>()
        mainRoot.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.forEach { file ->
            val text = file.readText(Charsets.UTF_8)
            if (file.name == "LocalNetworkAccessPolicy.kt" || file.name == "AndroidManifest.xml") return@forEach
            withoutComments(text).let { code ->
                for (token in forbidden) if (code.contains(token)) hits += file.name + ":" + token
            }
        }
        assertTrue("targetSdk 36 不应出现本地网络权限请求/常量：$hits", hits.isEmpty())
        assertFalse(
            "LocalNetworkAccessPolicy 当前对所有平台不应产生运行时申请",
            LocalNetworkAccessPolicy.requiresRuntimeRequest(targetSdk = 36, deviceSdk = 37),
        )
    }
}
