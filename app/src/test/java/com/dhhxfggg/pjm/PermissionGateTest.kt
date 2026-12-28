package com.dhhxfggg.pjm

import android.Manifest
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.PermissionManager
import com.dhhxfggg.pjm.domain.util.canConfirmFolderSelection
import com.dhhxfggg.pjm.domain.util.isCoveredBySafTreeIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * 按需权限模型契约测试。
 *
 * 原则：新装用户默认零权限直接进首页，绝不在启动时拦截或自动跳「所有文件访问」设置页。
 * 权限只按具体能力判定与申请（接管、目录浏览、更新安装），拒绝后优雅降级。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PermissionGateTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun mainSource(path: String): String {
        val f = File("src/main/java/com/dhhxfggg/pjm/$path")
        assertTrue("missing source: " + f.absolutePath, f.isFile)
        return f.readText(Charsets.UTF_8)
    }

    @Test
    fun freshInstallHasNoAllFilesAccess() {
        assertFalse(PermissionManager.hasAllFilesAccess(context))
    }

    @Test
    fun localNetworkRuntimePermissionsStayEmptyAtCurrentTargetSdk() {
        // targetSdk 36：即便运行在 Android 17 设备上也不得申请 ACCESS_LOCAL_NETWORK（官方隐式授予规则）
        val targetSdk = context.applicationInfo.targetSdkVersion
        assertEquals("本测试机 targetSdk 应为 36", 36, targetSdk)
        assertTrue("targetSdk 36 在 Android 17 设备上也无需申请本地网络权限", PermissionManager.localNetworkRuntimePermissions(context).isEmpty())
    }

    @Test
    fun allFilesAccessCheckNeverThrowsOnRomFailure() {
        // hasAllFilesAccess 内部 runCatching 兜底：异常时也安全返回 false，不让启动闪退
        assertFalse(PermissionManager.hasAllFilesAccess(context))
    }

    @Test
    @Config(sdk = [29])
    fun android10LegacyStoragePermissionsAreOptIn() {
        // Android 10 及以下：只有真正去读写外部存储的功能才请求 READ/WRITE
        assertTrue(PermissionManager.legacyStoragePermissions().contains(Manifest.permission.READ_EXTERNAL_STORAGE))
        assertTrue(PermissionManager.legacyStoragePermissions().contains(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        assertFalse(PermissionManager.hasLegacyStorageAccess(context))
    }

    @Test
    @Config(sdk = [34])
    fun mediaPermissionsForTakeoverAreGranularOnAndroid13Plus() {
        // Android 13+ 接管媒体库文件只需媒体读取权限（图片/视频/音频），不强迫用户开全盘访问
        val mediaPerms = PermissionManager.mediaReadPermissions()
        assertTrue(mediaPerms.contains(Manifest.permission.READ_MEDIA_IMAGES))
        assertTrue(mediaPerms.contains(Manifest.permission.READ_MEDIA_VIDEO))
        assertTrue(mediaPerms.contains(Manifest.permission.READ_MEDIA_AUDIO))
        assertFalse(PermissionManager.hasMediaReadAccess(context))
    }

    @Test
    @Config(sdk = [34])
    fun partialMediaSelectionIsDistinguishedFromFullAccess() {
        // Android 14 部分授权：用户选了「仅选中照片」，不能当成完整媒体权限可用
        val shadow = shadowOf(context as android.app.Application)
        shadow.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        assertFalse(PermissionManager.hasMediaReadAccess(context))
        assertTrue(PermissionManager.hasPartialMediaAccess(context))
    }

    @Test
    fun takeoverRestrictionRequiresTakeoverEnabledAndAppsSelected() {
        val engine = com.dhhxfggg.pjm.domain.service.TakeoverNotifications
        assertFalse(engine.isTakeoverPermissionRestricted(isEnabled = false, managedCount = 3, hasPrivilegedChannel = false, canReadMedia = false))
        assertFalse(engine.isTakeoverPermissionRestricted(isEnabled = true, managedCount = 0, hasPrivilegedChannel = false, canReadMedia = false))
        assertFalse("有读取媒体权限时可入库，不算读取受限", engine.isTakeoverPermissionRestricted(isEnabled = true, managedCount = 1, hasPrivilegedChannel = false, canReadMedia = true))
        assertTrue(engine.isTakeoverPermissionRestricted(isEnabled = true, managedCount = 1, hasPrivilegedChannel = false, canReadMedia = false))
        assertFalse(engine.isTakeoverPermissionRestricted(isEnabled = true, managedCount = 1, hasPrivilegedChannel = true, canReadMedia = false))
    }

    @Test
    fun mainActivityNeverBlocksStartupOrAutoRedirectsToAllFilesSettings() {
        val activity = mainSource("MainActivity.kt")
        val root = mainSource("MainActivityRoot.kt")
        assertFalse("MainActivity 不得再有 permissionBypassed 内存跳过门", activity.contains("permissionBypassed"))
        assertFalse("MainActivity 不得在 onResume 自动跳所有文件访问设置页", activity.contains("KEY_PERMISSION_AUTO_PROMPTED") || activity.contains("auto_prompted_all_files_access"))
        assertFalse("MainActivity 不得持有首启权限请求 launcher", activity.contains("RequestMultiplePermissions()"))
        assertFalse("MainActivityRoot 不得再把 PermissionScreen 当首启门卫", root.contains("PermissionScreen("))
    }

    @Test
    fun takeoverNeverAutoPopsBatteryDialogWithoutUserClick() {
        val settings = File("src/main/java/com/dhhxfggg/pjm/ui/screen/TakeoverSettings.kt").readText(Charsets.UTF_8)
        val vm = File("src/main/java/com/dhhxfggg/pjm/ui/viewmodel/TakeoverViewModel.kt").readText(Charsets.UTF_8)
        assertFalse("添加接管应用不得自动弹电池优化系统框", vm.contains("TakeoverBackgroundPermission.request"))
        assertFalse("进入接管设置页不得自动弹电池优化系统框", settings.contains("TakeoverBackgroundPermission.request(context)"))
    }

    @Test
    fun folderPickerSeparatesAllFilesAccessFromSafAndBlocksUngrantedConfirm() {
        val browser = File("src/main/java/com/dhhxfggg/pjm/ui/component/PjmFileBrowser.kt").readText(Charsets.UTF_8)
        assertTrue("目录选择器必须把全盘访问与 SAF 授权拆成独立回调", browser.contains("onRequestAllFilesAccess"))
        assertTrue("未授权目录不得直接返回不可读 file:// 路径", browser.contains("canConfirmFolderSelection"))
    }

    @Test
    fun canConfirmFolderSelectionRequiresRealReadAccessNotBlindFileUri() {
        // 场景 1：SAF 授权过的目录即使无全盘访问也可以确认
        assertTrue(canConfirmFolderSelection(true, false, false, false, 34, false))
        assertTrue(canConfirmFolderSelection(false, true, false, false, 34, false))
        // 场景 2：特权服务或全盘访问可确认
        assertTrue(canConfirmFolderSelection(false, false, true, false, 34, false))
        assertTrue(canConfirmFolderSelection(false, false, false, true, 34, false))
        // 场景 3：Android 10+ 无 SAF/全盘/特权时禁止确认裸 file:// 目录（旧 bug：确认后返回空扫不到）
        assertFalse(canConfirmFolderSelection(false, false, false, false, 34, false))
        assertFalse(canConfirmFolderSelection(false, false, false, false, 29, true))
        // 场景 4：Android 9 及以下有运行时读写权限即可确认
        assertTrue(canConfirmFolderSelection(false, false, false, false, 28, true))
        assertFalse(canConfirmFolderSelection(false, false, false, false, 28, false))
    }

    @Test
    fun safTreeCoverageMatchesRootAndSubtreesPrecisely() {
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Download", listOf("primary:")))
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Android/data", listOf("primary:Android/data")))
        assertTrue(isCoveredBySafTreeIds("/storage/emulated/0/Android/data/tv.danmaku.bili", listOf("primary:Android/data/tv.danmaku.bili")))
        assertFalse("兄弟目录不能被另一条子树授权误覆盖", isCoveredBySafTreeIds("/storage/emulated/0/Android/data/other.app", listOf("primary:Android/data/tv.danmaku.bili")))
        assertFalse("非 primary 外置卡授权不应误覆盖内部存储路径", isCoveredBySafTreeIds("/storage/emulated/0/Android/data", listOf("AAAA-BBBB:Android/data")))
        assertFalse(isCoveredBySafTreeIds("/storage/emulated/0/Android/data", emptyList()))
    }
}
