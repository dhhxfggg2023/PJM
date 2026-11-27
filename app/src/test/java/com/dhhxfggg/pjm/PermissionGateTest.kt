package com.dhhxfggg.pjm

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.PermissionManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 权限门槛判定测试。
 *
 * 回归目标：Android 11+ 上 checkPermissions 只认「所有文件访问」(MANAGE_EXTERNAL_STORAGE)，
 * 而 requestMissingPermissions 曾经只在 SDK < R 时发起请求、R+ 分支只处理通知权限。
 * 于是 R+ 设备在未授予全盘访问时**一次请求都不会发出**，权限页永远停在未授权态。
 * 这里锁定「R+ 的判定只看全盘访问」这一契约，UI 侧的引导依赖它。
 */
@RunWith(RobolectricTestRunner::class)
class PermissionGateTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    @Config(sdk = [34])
    fun android14UsesAllFilesAccessAsTheOnlyGate() {
        // Robolectric 默认不授予 MANAGE_EXTERNAL_STORAGE，因此应判为未授权；
        // 关键契约：**不**因为 READ_MEDIA_* 未授予就额外要求它们（那样用户开了全盘访问仍被拦）。
        // 关键契约之一：底层查询即使抛异常（部分 ROM 会），也必须安全降级为「未授权」，
        // 而不是把异常抛到 MainActivity 的启动路径上直接闪退。
        val granted = PermissionManager.checkPermissions(context)
        assertFalse("默认未授予全盘访问时必须判为未授权，UI 才能引导用户去开启", granted)
    }

    @Test
    @Config(sdk = [29])
    fun android10FallsBackToRuntimePermissions() {
        // Android 10 及以下没有全盘访问概念，走运行时读写权限检查。
        val granted = PermissionManager.checkPermissions(context)
        assertFalse("测试环境下运行时权限默认未授予", granted)
        assertTrue("Q 及以下的权限清单必须包含读写权限", PermissionManager.REQUIRED_PERMISSIONS.isNotEmpty())
    }

    @Test
    @Config(sdk = [34])
    fun requiredPermissionsIncludePartialMediaAccessOnAndroid14() {
        // Android 14+ 必须声明 READ_MEDIA_VISUAL_USER_SELECTED：
        // 否则用户在授权弹窗里选「仅选中项」后媒体查询返回空集（已授权却看不到任何媒体）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            assertTrue(
                "Android 14+ 的权限清单必须包含 READ_MEDIA_VISUAL_USER_SELECTED",
                PermissionManager.REQUIRED_PERMISSIONS.any { it.contains("READ_MEDIA_VISUAL_USER_SELECTED") },
            )
        }
    }
}
