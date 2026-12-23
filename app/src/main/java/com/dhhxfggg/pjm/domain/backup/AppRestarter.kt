package com.dhhxfggg.pjm.domain.backup

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import com.dhhxfggg.pjm.domain.util.PjmLogger

/**
 * 全量恢复后的进程重启（O13 / O14 共用）。
 *
 * ### 为什么恢复后必须重启进程而不是在原地继续跑
 * - `RoomDatabase.close()` 会永久关闭 `CloseBarrier`，Hilt 单例图里注入的 `AppDatabase` 一旦 close，
 *   除非把新实例塞回 Hilt（做不到），否则其它页面（主页、查看器、聊天）继续拿旧实例会直接崩；
 * - 各 ViewModel 已订阅的 `StateFlow`、协程缓存、在跑的索引/播放/下载任务仍引用旧内存状态。
 *
 * 用 `AlarmManager.setExact`（失败回退 `set`）在 1 秒后拉起应用启动页，再结束当前进程：
 * 新进程从磁盘加载已恢复并通过校验的数据库与偏好，所有单例天然干净。
 */
object AppRestarter {
    fun restartAfterRestore(
        context: Context,
        delayMs: Long = 1_200L,
        killProcessNow: (Int) -> Unit = { Process.killProcess(it) },
    ) {
        val app = context.applicationContext
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val pi =
                PendingIntent.getActivity(
                    app,
                    RESTART_REQUEST_CODE,
                    launch,
                    PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val triggerAt = System.currentTimeMillis() + delayMs
            runCatching {
                if (am != null) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi) else pi.send()
            }.onFailure { e ->
                PjmLogger.w("AppRestarter", "AlarmManager 重启调度失败，立即拉起", e)
                runCatching { pi.send() }
            }
        }
        // 给 AlarmManager 的 pending intent 留出注册窗口后结束进程
        Thread.sleep(300)
        runCatching { SystemClock.elapsedRealtime() }
        killProcessNow(Process.myPid())
    }

    private const val RESTART_REQUEST_CODE = 0x51504A4D
}
