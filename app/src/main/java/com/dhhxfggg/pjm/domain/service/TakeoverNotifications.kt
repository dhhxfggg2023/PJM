package com.dhhxfggg.pjm.domain.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.shizuku.ShizukuBridge
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.PermissionManager
import com.dhhxfggg.pjm.domain.util.PjmLogger

/**
 * 应用接管的通知（渠道登记 + 两类提醒），前台服务与兜底任务共用。
 *
 * 抽出来的原因：现在有两条执行路径（常驻前台服务 / JobScheduler 兜底），
 * 两条都要能发「原文件删不掉」「读不到相册索引」的提醒，通知代码只能有一份。
 */
object TakeoverNotifications {
    private const val TAG = "TakeoverNotifications"

    const val CHANNEL_SERVICE = "takeover_service"
    const val CHANNEL_FAILURE = "takeover_failure"

    const val NOTIFICATION_ID_SERVICE = 1002
    private const val NOTIFICATION_ID_FAILURE = 1003
    private const val NOTIFICATION_ID_QUERY_FAILED = 1004
    private const val NOTIFICATION_ID_PERMISSION = 1005

    /** 「接管受限」提醒的限流：每 6 小时最多一条，避免 3 分钟一轮的心跳把通知栏刷屏 */
    private const val PERMISSION_NOTICE_INTERVAL_MS = 6L * 60 * 60 * 1000
    private const val PREFS_NAME = "takeover_notice_state"
    private const val KEY_PERMISSION_NOTICE_AT = "permission_notice_at"

    /** 失败通知携带的 uri 列表（点击后回到「删除原件」确认弹窗） */
    const val EXTRA_FAILED_URIS = "extra_takeover_failed_uris"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val serviceChannel =
            NotificationChannel(
                CHANNEL_SERVICE,
                context.getString(R.string.takeover_channel_service),
                // 从 IMPORTANCE_LOW 降到 IMPORTANCE_MIN。
                //
                // MIN 与 LOW 的区别正是用户能感知的那一层：
                //  - LOW：没有声音、没有横幅，但**仍然占通知栏一行**
                //  - MIN：不占通知栏（只在系统「通知」设置里留一条记录）
                //
                // 接管是纯后台的观察者，用户不需要知道它一直在跑 ——
                // 它没有任何要他处理的事（出错才走 failure 渠道）。
                // 所以这一档应该是 MIN。
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = context.getString(R.string.takeover_channel_service_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                // 锁屏上也不显示：这是「后台在跑」，不是需要你看的消息
                lockscreenVisibility = android.app.Notification.VISIBILITY_SECRET
            }
        val failureChannel =
            NotificationChannel(
                CHANNEL_FAILURE,
                context.getString(R.string.takeover_channel_failure),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.takeover_channel_failure_desc)
            }
        manager.createNotificationChannels(listOf(serviceChannel, failureChannel))
    }

    /**
     * 删除失败通知：文件已经安全入库，只是原文件还在相册。
     * 点击回到 App 的「删除原件」确认弹窗，用户走系统删除流程重试。
     */
    fun notifyDeleteFailures(
        context: Context,
        uris: List<Uri>,
    ) {
        // 走应用内提示而不是系统通知：与整体视觉一致，也不在通知栏留下一次性提醒。
        // 失败明细仍写进日志与「删除失败」页，用户回到应用后能看到完整的重试入口。
        AppNoticeBus.post(
            AppNoticeBus.Notice(
                title = context.getString(R.string.takeover_failure_title),
                detail = context.getString(R.string.takeover_failure_text, uris.size),
                tone = AppNoticeBus.Tone.Warning,
                durationMs = 4500L,
            ),
        )
    }

    /**
     * 接管是否「受限」：既没有「所有文件访问」(MANAGE_EXTERNAL_STORAGE)，也没有特权服务兜底。
     *
     * 触发路径：Android 11+ 上没有全盘访问时，MediaStore 仍然能**查到**新行，
     * 但 openInputStream 会被系统拒绝 —— 表现为「每轮都失败、用户什么也看不到」。
     * 特权服务（内置 shell 身份 / Shizuku / root）可用时文件仍能读到，所以不算受限。
     *
     * 这里只用内存态判断（[ShizukuBridge.isAvailable] 读 StateFlow、权限检查是本地开关），
     * 因为它在通知构建与每轮扫描开头都会被调用，不能引入会阻塞的 IPC。
     */
    fun isRestricted(context: Context): Boolean = !ShizukuBridge.isAvailable() && !PermissionManager.checkPermissions(context)

    /**
     * 「接管受限」失败通知。
     *
     * 触发路径：扫描开始时发现受限，或本轮确实因为读不到文件而入库失败（见 TakeoverScanEngine）。
     * 这类失败若只落日志，用户只会觉得「保存了但 PJM 里没有」；通知限流 6 小时，点开直达权限页。
     */
    fun notifyPermissionRestricted(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        // 限流保留：扫描每 3 分钟一轮，不限流会让同一条提示反复刷屏
        if (now - prefs.getLong(KEY_PERMISSION_NOTICE_AT, 0L) < PERMISSION_NOTICE_INTERVAL_MS) return
        AppNoticeBus.post(
            AppNoticeBus.Notice(
                title = context.getString(R.string.takeover_permission_restricted_title),
                detail = context.getString(R.string.takeover_permission_restricted_text),
                tone = AppNoticeBus.Tone.Warning,
                durationMs = 5000L,
            ),
        )
        prefs.edit { putLong(KEY_PERMISSION_NOTICE_AT, now) }
        PjmLogger.w(TAG, "已弹出「接管受限」应用内提示（缺少所有文件访问且无特权服务）")
    }

    /** 连续读不到相册索引时提醒：不是「没有新文件」，而是接管暂时失效 */
    fun notifyQueryFailure(context: Context) {
        AppNoticeBus.post(
            AppNoticeBus.Notice(
                title = context.getString(R.string.takeover_query_failed_title),
                detail = context.getString(R.string.takeover_query_failed_text),
                tone = AppNoticeBus.Tone.Warning,
                durationMs = 4500L,
            ),
        )
        PjmLogger.w(TAG, "已弹出「接管暂时失效」应用内提示")
    }
}
