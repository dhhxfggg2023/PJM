package com.dhhxfggg.pjm.domain.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dhhxfggg.pjm.domain.util.PjmLogger

/**
 * 开机自启：让「保存即入库」在重启后依然生效。
 *
 * 只在 BOOT_COMPLETED 时动作；真正的判断（列表是否为空、总开关是否打开）
 * 全部交给 [TakeoverStarter]，本类只做转发，不持有任何状态。
 *
 * 注意：部分 ROM 的自启动管理会拦截开机广播，
 * 此时观察者会在用户下次打开 App 时由 Application 拉起 —— 功能不丢，只是晚一点。
 */
class TakeoverBootReceiver : BroadcastReceiver() {
    /**
     * 开机广播里启动进程内观察者 + 登记兜底 Job。
     *
     * 相比旧实现简单很多：以前要在 onReceive 的同步路径上抢着调用
     * startForegroundService（Android 12+ 会拒绝迟到的后台前台服务启动，被拒就再也拉不起来）；
     * 现在只是启动一个进程内对象并登记 Job，没有启动限制，也不会因为被拒而永久失效。
     * 数量判断仍用缓存的快速值（onReceive 里做主线程 DB 查询会卡住甚至抛异常），
     * 真正的权威列表由观察者启动后核对（为空会自己停掉）。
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
