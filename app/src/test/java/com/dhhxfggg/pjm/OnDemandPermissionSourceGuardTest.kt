package com.dhhxfggg.pjm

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
}
