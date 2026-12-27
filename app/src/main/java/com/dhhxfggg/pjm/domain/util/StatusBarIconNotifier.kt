package com.dhhxfggg.pjm.domain.util

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dhhxfggg.pjm.R

/**
 * 状态栏常驻小图标（按需开启的静默通知）。
 *
 * ### 为什么用通知而不是前台服务
 * 普通第三方 App 想让状态栏出现小图标，唯一正规途径就是投递一条通知；
 * 前台服务会强制把通知渠道提到 IMPORTANCE_LOW 且不可划掉，代价太高，
 * 这里只发一条普通 `ongoing` 通知：不占前台服务身份、不申请电池优化、
 * 用户可在下拉栏折叠或划掉，划掉后图标随即消失。
 *
 * ### 权限与开关
 * 默认关闭，绝不自动弹权限框；用户在「外观」页手动打开时，
 * Android 13+ 若未授予 [Manifest.permission.POST_NOTIFICATIONS] 会弹出系统授权请求，
 * 只有权限已授予时才真正投递通知，否则保持关闭。
 */
internal object StatusBarIconNotifier {
    internal const val CHANNEL_ID = "pjm_status_bar_icon"
    internal const val NOTIFICATION_ID = 0x504A4D01

    /** 渠道重要性：IMPORTANCE_MIN 不出现在状态栏；IMPORTANCE_LOW 才可能出现小图标 */
    internal const val CHANNEL_IMPORTANCE = NotificationManager.IMPORTANCE_LOW

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun manager(context: Context): NotificationManager? = context.getSystemService(NotificationManager::class.java)

    /**
     * 按开关同步常驻通知：
     * - 开启且已授权 → 建渠道并投递（幂等，重复调用不会叠加通知）；
     * - 关闭或未授权 → 撤销通知。
     *
     * 渠道重要性只能创建时设定；如果用户此前手动改过该渠道，系统以用户设置为准，
     * 这里不强行覆盖，避免把「用户手动隐藏图标」的意愿顶掉。
     */
    fun sync(
        context: Context,
        enabled: Boolean,
    ): Boolean {
        val nm = manager(context) ?: return false
        if (!enabled || !hasPermission(context)) {
            runCatching { nm.cancel(NOTIFICATION_ID) }
            return false
        }
        return runCatching {
            ensureChannel(context, nm)
            nm.notify(NOTIFICATION_ID, buildNotification(context))
            true
        }.getOrDefault(false)
    }

    fun ensureChannel(
        context: Context,
        manager: NotificationManager,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.status_bar_icon_channel_name),
                CHANNEL_IMPORTANCE,
            )
        channel.setShowBadge(false)
        channel.enableVibration(false)
        channel.enableLights(false)
        channel.lockscreenVisibility = Notification.VISIBILITY_SECRET
        manager.createNotificationChannel(channel)
    }

    fun buildNotification(context: Context): Notification {
        val title = context.getString(R.string.status_bar_icon_title)
        return NotificationCompat
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_status_bar_icon)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.status_bar_icon_desc))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setShowWhen(false)
            .setAutoCancel(false)
            .build()
    }
}
