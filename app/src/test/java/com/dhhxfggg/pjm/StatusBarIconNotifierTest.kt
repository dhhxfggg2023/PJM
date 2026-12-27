package com.dhhxfggg.pjm

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.StatusBarIconNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 状态栏常驻小图标契约：
 * - 渠道重要性必须是 IMPORTANCE_LOW（IMPORTANCE_MIN 不出现在状态栏）；
 * - 通知必须带单色小图标、静默、ongoing，不能弹提示音/震动/角标；
 * - 开关关闭或通知权限被收回时必须撤销通知；
 * - 默认关闭：不申请权限、不投递任何通知。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StatusBarIconNotifierTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun channelUsesLowImportanceAndIsSilent() {
        val nm = StatusBarIconNotifier.manager(context)!!
        StatusBarIconNotifier.ensureChannel(context, nm)
        val channel = nm.getNotificationChannel(StatusBarIconNotifier.CHANNEL_ID)!!
        assertEquals(StatusBarIconNotifier.CHANNEL_IMPORTANCE, channel.importance)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertFalse(channel.shouldVibrate())
    }

    @Test
    fun notificationIsOngoingSilentAndCarriesMonochromeSmallIcon() {
        val notification = StatusBarIconNotifier.buildNotification(context)
        assertTrue(notification.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0)
        // 不做 FLAG_NO_CLEAR：用户可在下拉栏划掉隐藏图标，避免变成无法摆脱的常驻通知
        assertEquals(0, notification.flags and android.app.Notification.FLAG_NO_CLEAR)
        assertTrue(notification.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertTrue(notification.smallIcon != null || notification.icon != 0)
        assertEquals(context.getString(com.dhhxfggg.pjm.R.string.status_bar_icon_title), notification.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertEquals("下拉栏只要标题+小图标，小字留空", null, notification.extras.getString(android.app.Notification.EXTRA_TEXT))
    }

    @Test
    fun syncRespectsSwitchAndPermission() {
        val nm = StatusBarIconNotifier.manager(context)!!
        // 默认关闭：不投递通知
        assertFalse(StatusBarIconNotifier.sync(context, false))
        assertEquals(0, shadowOf(nm).activeNotifications.size)
        // 权限未授予时，即使开关打开也不投递
        if (!StatusBarIconNotifier.hasPermission(context)) {
            assertFalse(StatusBarIconNotifier.sync(context, true))
            assertEquals(0, shadowOf(nm).activeNotifications.size)
        }
    }

    @Test
    fun syncPostsPersistentNotificationWhenGrantedAndCancelsWhenDisabled() {
        val nm = StatusBarIconNotifier.manager(context)!!
        shadowOf(nm).setNotificationsEnabled(true)
        shadowOf(context as android.app.Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(StatusBarIconNotifier.hasPermission(context))
        assertTrue(StatusBarIconNotifier.sync(context, enabled = true))
        assertEquals(1, shadowOf(nm).activeNotifications.size)
        // 重复同步幂等，不会叠加第二条
        assertTrue(StatusBarIconNotifier.sync(context, enabled = true))
        assertEquals(1, shadowOf(nm).activeNotifications.size)
        // 关闭开关立即撤销
        assertFalse(StatusBarIconNotifier.sync(context, enabled = false))
        assertEquals(0, shadowOf(nm).activeNotifications.size)
    }
}
