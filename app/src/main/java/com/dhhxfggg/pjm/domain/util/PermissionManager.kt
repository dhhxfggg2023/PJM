package com.dhhxfggg.pjm.domain.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * 按需文件/存储权限的纯判定与跳转工具。
 *
 * 本类**不做任何「全应用放行门」**：PJM 的资源柜、阅读、播放、聊天、系统选择器导入、
 * 数据备份均不需要存储权限。只有在用户主动使用以下能力时才查询或申请对应权限：
 * - 应用接管 / 直接浏览公共目录：可选「所有文件访问」，或仅授予媒体读取权限（入库可用，
 *   静默删除原件仍需全盘访问或特权服务，界面如实说明）；
 * - Android 10 及以下直接访问共享存储：`READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE`。
 *
 * 所有跳转设置页的方法**只在用户点击明确入口时调用**，启动流程绝不自动调用。
 */
object PermissionManager {
    /** Android 13+ 细粒度媒体读取权限（按需申请，不含 VISUAL_USER_SELECTED 单申请语义）。 */
    fun mediaReadPermissions(): Array<String> =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_AUDIO,
                )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    /**
     * Android 14+ 一并申请 `READ_MEDIA_VISUAL_USER_SELECTED`，让选「仅选中照片」的用户得到部分授权信号；
     * 其他版本与 [mediaReadPermissions] 相同。
     */
    fun mediaReadRequestPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mediaReadPermissions() + Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        } else {
            mediaReadPermissions()
        }

    /** Android 10 及以下共享存储读写运行时权限（Q 以上返回空数组）。 */
    fun legacyStoragePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            emptyArray()
        }

    /**
     * 是否持有「所有文件访问」（Android 11+）或旧版读写权限（Android 10 及以下）。
     *
     * 注意：拥有全盘访问时 Android 13+ 的 `READ_MEDIA_*` 在 PackageManager 里仍显示未授予，
     * 因此 [hasMediaReadAccess] 会先检查全盘访问。
     */
    fun hasAllFilesAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        }
        return hasLegacyStorageAccess(context)
    }

    /** 是否持有 Android 10 及以下运行时读写权限（API 29+ 返回 false）。 */
    fun hasLegacyStorageAccess(context: Context): Boolean {
        val perms = legacyStoragePermissions()
        if (perms.isEmpty()) return false
        return perms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    /**
     * 是否持有完整的媒体读取权限（图片 + 视频 + 音频），或已持有全盘访问。
     * 接管扫描要同时读图、视频和音频，只给其中一类时[hasPartialMediaAccess]返回 true。
     */
    fun hasMediaReadAccess(context: Context): Boolean {
        if (hasAllFilesAccess(context)) return true
        return mediaReadPermissions().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    /**
     * 是否属于「部分媒体授权」：例如 Android 14 用户只选了部分照片，或 Android 13+ 只授了图片没授音频。
     */
    fun hasPartialMediaAccess(context: Context): Boolean {
        if (hasAllFilesAccess(context) || hasMediaReadAccess(context)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        return mediaReadPermissions().any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    /**
     * 接管是否具备「读取新文件」的能力（全盘访问、媒体读取权限或特权服务任一即可）。
     */
    fun canReadTakeoverMedia(context: Context): Boolean = hasMediaReadAccess(context)

    /**
     * 本地网络权限（Android 17 / API 37 起强制）的按需申请列表。
     * 规则由 [LocalNetworkAccessPolicy] 单一持有：targetSdk < 37 时由系统通过 `INTERNET` 隐式授予，
     * 官方要求不得声明或运行时申请，因此当前 targetSdk 36 恒返回空数组；未来升到 37 后才会非空。
     * 调用方只在此数组非空时才可发起申请，启动流程与现有界面均不得提前弹出。
     */
    fun localNetworkRuntimePermissions(context: Context): Array<String> =
        LocalNetworkAccessPolicy.runtimeRequestPermissions(
            context.applicationInfo.targetSdkVersion,
            Build.VERSION.SDK_INT,
        )

    /**
     * 打开系统「所有文件访问」专属设置页（Android 11+）。**只在用户明确点击时调用。**
     * 低版本退化为应用详情页。
     */
    fun openAllFilesAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appSpecific =
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:" + context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            if (runCatching { context.startActivity(appSpecific) }.isSuccess) return
            val general =
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            if (runCatching { context.startActivity(general) }.isSuccess) return
        }
        openAppDetailsSettings(context)
    }

    /** 打开系统应用详情设置页（用户可在此管理媒体权限开关）。 */
    fun openAppDetailsSettings(context: Context) {
        val intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        runCatching { context.startActivity(intent) }
            .onFailure { e -> PjmLogger.w("PermissionManager", "打开应用详情设置失败: " + e.message) }
    }
}
