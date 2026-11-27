package com.dhhxfggg.pjm.domain.util

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * 运行时权限的判定与引导。
 *
 * Android 11+ 以「所有文件访问」作为唯一门槛，Android 10 及以下退化为运行时读写权限。
 */
object PermissionManager {
    /**
     * 获取全应用运行所需的最基础权限。
     * 现代 Android (13+) 推荐使用系统 Picker，因此这里仅保留兼容性权限。
     *
     * Android 13+ 开启「所有文件访问」（MANAGE_EXTERNAL_STORAGE）后，系统已放行全部共享存储，
     * 但 checkSelfPermission(READ_MEDIA_*) 仍返回 DENIED。因此 [checkPermissions] 在 R+
     * 只以全盘访问为门槛，本常量只用于需要单独按需申请媒体权限的场景。
     */
    val REQUIRED_PERMISSIONS: Array<String> =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                // Android 13+ 通常无需全局存储权限，媒体权限按需申请；
                // READ_MEDIA_AUDIO 必须与 manifest 保持一致，否则音频权限永远申请不到。
                //
                // Android 14+ 必须一并请求 READ_MEDIA_VISUAL_USER_SELECTED：否则用户在
                // 「仅选中项 / 全部允许」中选择前者时，系统只授予选中项访问权，而本应用
                // 未声明该权限，媒体查询会返回空集，表现为「已授权却看不到任何媒体」。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    arrayOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_AUDIO,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                    )
                } else {
                    arrayOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VIDEO,
                        Manifest.permission.READ_MEDIA_AUDIO,
                    )
                }
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                // Android 11-12：只需要读取权限
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            else -> {
                // Android 10 及以下：需要读写权限
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                )
            }
        }

    /**
     * 检查核心权限是否已授予。
     *
     * Android 11+ 的硬性门槛是「所有文件访问」（MANAGE_EXTERNAL_STORAGE）：
     * - 授予后系统即允许读写全部共享存储（含媒体），但 READ_MEDIA_* 与
     *   READ_EXTERNAL_STORAGE 的 checkSelfPermission 仍返回 DENIED；
     * - 因此 R+ 只以 isExternalStorageManager() 作为放行条件，避免用户已开全盘访问
     *   却因媒体权限「未授予」而被永久拦在权限页。
     *
     * Android 10 及以下没有全盘概念，退化为运行时读写权限检查。
     */
    fun checkPermissions(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 这行在 MainActivity 的启动路径上：某些 ROM / 系统服务异常时
            // isExternalStorageManager() 会抛异常（而不是返回 false），
            // 未加防护就是「一打开应用就闪退」，用户完全无从恢复。
            // 失败时保守地判为「未授权」——最坏只是多显示一次权限引导页，
            // 绝不会在未授权状态下放行。
            return runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        }
        // Android 10 及以下：逐个检查运行时读写权限
        return REQUIRED_PERMISSIONS.all { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
    }

    /** 打开系统权限设置页：R+ 优先引导到「所有文件访问」，其余落到应用详情页 */
    fun openPermissionSettings(activity: Activity) {
        // R+ 且尚未授予全盘访问时，直接跳到该权限的专属设置页。
        // isExternalStorageManager() 必须与 checkPermissions 一样做异常防护：
        // 这个函数现在被放在 MainActivity 的启动路径上，某些 ROM 抛异常时
        // 未防护就等于「一打开应用就闪退」—— 而且崩溃点从 checkPermissions
        // 挪到了这里，更难联想到权限。判定失败时保守地当作「未授权」，
        // 正好就是要引导用户去开启的那条分支。
        val hasAllFiles =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        if (!hasAllFiles && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent =
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:${activity.packageName}")
                    }
                activity.startActivity(intent)
            } catch (e: Exception) {
                // 兜底再失败（ActivityNotFoundException 等）时保持静默：
                // 权限页本身还有「打开设置」按钮，最坏是不跳转，绝不能因此崩溃。
                runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    .onFailure { PjmLogger.w("PermissionManager", "打开权限设置页失败: " + it.message) }
            }
        } else {
            try {
                val intent =
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", activity.packageName, null)
                    }
                activity.startActivity(intent)
            } catch (e: Exception) {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }
}
