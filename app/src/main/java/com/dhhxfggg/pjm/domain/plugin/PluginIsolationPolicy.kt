package com.dhhxfggg.pjm.domain.plugin

import android.app.Application
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Process

/**
 * 通用插件的隔离进程选择策略（纯 Kotlin 判定逻辑 + 少量 Android 进程查询）。
 *
 * 隔离进程（isolatedProcess=true）没有应用 UID，读不到 filesDir 下的 DEX，也不能使用
 * 主进程的 Hilt/数据库等组件，因此只在高版本（Android 8.0+ 才有 InMemoryDexClassLoader）
 * 的真机上启用；单元测试环境没有真实 Binder 服务，回退主进程直载。
 */
object PluginIsolationPolicy {
    const val MIN_ISOLATED_API = 26

    fun shouldUseIsolatedProcess(
        sdkInt: Int,
        robolectric: Boolean,
    ): Boolean = !robolectric && sdkInt >= MIN_ISOLATED_API

    /** 当前进程是否以普通（非 isolatedProcess）身份运行：只有它才执行主进程的 Application.onCreate 初始化。 */
    fun isMainProcess(isolated: Boolean): Boolean = !isolated

    fun isMainProcess(application: Application): Boolean = isMainProcess(isIsolatedProcess(application))

    /**
     * 在 Application.onCreate 里判断当前进程是否是隔离进程。
     * API 29+ 用系统精确判定；26~28 用 ActivityManager 进程名兜底（getProcessName 需 API 28，这里不用）。
     */
    fun isIsolatedProcess(application: Application): Boolean {
        if (Build.VERSION.SDK_INT >= 29) return Process.isIsolated()
        if (Build.VERSION.SDK_INT < MIN_ISOLATED_API) return false
        val manager = application.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return false
        val name = manager.runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }?.processName ?: return false
        return name.endsWith(":plugin")
    }

    /** Manifest 中 :plugin 宿主服务是否已声明为 isolatedProcess（供守卫测试与自身校验）。 */
    fun isHostServiceIsolated(context: Context): Boolean {
        val app = context.applicationContext as? Application ?: return false
        val info =
            runCatching {
                @Suppress("Deprecation")
                app.packageManager.getServiceInfo(
                    android.content.ComponentName(app, "com.dhhxfggg.pjm.domain.plugin.ipc.RemotePluginHostService"),
                    0,
                )
            }.getOrNull() ?: return false
        return (info.flags and ServiceInfo.FLAG_ISOLATED_PROCESS) != 0
    }
}
