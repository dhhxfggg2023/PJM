package com.dhhxfggg.pjm.domain.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dhhxfggg.pjm.domain.util.PjmLogger

/**
 * 开机自启：让「保存即入库」在重启后依然生效。
 *
 * 只在 BOOT_COMPLETED 时动作；真正的判断（列表是否为空、能否启动前台服务）
 * 全部交给 [TakeoverStarter]，本类只做转发，不持有任何状态。
 *
 * 注意：部分 ROM 的自启动管理会拦截开机广播，
 * 此时服务会在用户下次打开 App 时由 Application 拉起 —— 功能不丢，只是晚一点。
 */
class TakeoverBootReceiver : BroadcastReceiver() {
    /**
     * 开机广播必须在 onReceive 的同步路径上就把服务拉起来。
     *
     * 启动决策必须在 onReceive 的同步路径上完成：广播返回后进程随时可能被降权，
     * Android 12+ 对后台启动前台服务的限制会让迟到的 startForegroundService 直接被拒。
     * 这里同步调用 [TakeoverStarter.startOnBoot]，并用 goAsync + finish 给系统一个短暂的工作窗口；
     * 失败写入 [TakeoverPrefs.bootFailureCount] 及原因，设置页据此提示「重启后接管没能自己起来」。
     */
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        PjmLogger.i(TAG, "开机完成，尝试恢复应用接管")
        // goAsync 让这次广播的进程优先级多撑一小会儿（约 10 秒上限），
        // 足够覆盖"查一次列表 + startForegroundService"这段同步/近同步工作。
        val pending = runCatching { goAsync() }.getOrNull()
        try {
            TakeoverStarter.startOnBoot(context)
        } catch (t: Throwable) {
            // 广播里的任何失败都要留下计数与原因，设置页才能展示开机自启失败（见 TakeoverPrefs.bootFailure*）。
            TakeoverPrefs.recordBootFailure(context, t.javaClass.simpleName + ": " + (t.message ?: ""))
            PjmLogger.w(TAG, "开机恢复接管失败: " + t.javaClass.simpleName + ": " + t.message)
        } finally {
            runCatching { pending?.finish() }
        }
    }

    companion object {
        private const val TAG = "TakeoverBootReceiver"
    }
}
