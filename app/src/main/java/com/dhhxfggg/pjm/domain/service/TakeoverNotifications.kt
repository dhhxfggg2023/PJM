package com.dhhxfggg.pjm.domain.service

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.shizuku.ShizukuBridge
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.PermissionManager
import com.dhhxfggg.pjm.domain.util.PjmLogger

/**
 * 应用接管的**应用内**提醒（没有任何系统通知）。
 *
 * ### 为什么这里一条系统通知都不发
 * 用户要求「系统通知永远都不要出现」。前台服务那条常驻通知无法隐藏 ——
 * 系统会把它的渠道重要性从 MIN 强制提升到 LOW（见 [TakeoverWatcher] 的说明），
 * 所以整套通知渠道（`takeover_service` / `takeover_failure`）连同前台服务一起删掉了。
 *
 * 接管需要让用户知道的只有三类事，全部走应用内提示条（[AppNoticeBus]）：
 * 1. 原文件删不掉 —— 文件已安全入库，只是相册里还留着，回应用内能看到重试入口；
 * 2. 接管受限 —— 缺「所有文件访问」且无特权服务，新文件读不出来；
 * 3. 相册索引读不到 —— 只要不是权限问题，就是接管暂时失效。
 *
 * 应用内提示条不会在通知栏留痕、不会响、不会震动；用户不在应用里时看不到，
 * 但对应的失败明细都写在数据库里，「应用接管」设置页会如实显示数量。
 */
object TakeoverNotifications {
    private const val TAG = "TakeoverNotifications"

    /**
     * 「接管受限」提醒的限流：每 6 小时最多一条。
     *
     * 保留限流的原因：观察者每 3 分钟一轮心跳，不限流会让同一条提示反复刷屏。
     * 提示条本身只在应用内可见，但重复弹出仍然很吵。
     */
    private const val PERMISSION_NOTICE_INTERVAL_MS = 6L * 60 * 60 * 1000
    private const val PREFS_NAME = "takeover_notice_state"
    private const val KEY_PERMISSION_NOTICE_AT = "permission_notice_at"

    /**
     * 失败通知携带的 uri 列表（点击后回到「删除原件」确认弹窗）。
     *
     * 保留这个常量与对应的 Intent 处理链：它现在由应用内提示的点击路径复用，
     * 主界面按 EXTRA 解析后会触发系统删除流程。
     */
    const val EXTRA_FAILED_URIS = "extra_takeover_failed_uris"

    /**
     * 删除失败提醒：文件已经安全入库，只是原文件还在相册。
     * 用户回到应用后能在「应用接管」页看到失败数量与重试入口。
     */
    fun notifyDeleteFailures(
        context: Context,
        uris: List<Uri>,
    ) {
        AppNoticeBus.post(
            AppNoticeBus.Notice(
                title = context.getString(R.string.takeover_failure_title),
                detail = context.getString(R.string.takeover_failure_text, uris.size),
                tone = AppNoticeBus.Tone.Warning,
                durationMs = AppNoticeBus.WARNING_DURATION_MS + 400L,
                // 带上真实 URI 列表：界面据此提供「重试删除」入口，
                // 用户点进去能真正重试，而不是只看到一个没有出口的数字。
                failedUris = uris.map { it.toString() },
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
     * 因为它在每轮扫描开头都会被调用，不能引入会阻塞的 IPC。
     */
    fun isRestricted(context: Context): Boolean =
        isTakeoverPermissionRestricted(
            isEnabled = TakeoverPrefs.isEnabled(context),
            managedCount = TakeoverPrefs.managedCount(context),
            hasPrivilegedChannel = ShizukuBridge.isAvailable(),
            canReadMedia = PermissionManager.hasMediaReadAccess(context),
        )

    /**
     * 纯判定：只有「用户已开启接管 + 已选择接管应用 + 缺少特权通道 + 没有任何读取媒体权限」时才算受限。
     *
     * 新装用户没开接管、或只给了媒体权限（能入库但不能静默删原件）时，都**不**算受限、不弹提示，
     * 避免「从没用过接管的用户被提醒缺全盘权限」。
     */
    fun isTakeoverPermissionRestricted(
        isEnabled: Boolean,
        managedCount: Int,
        hasPrivilegedChannel: Boolean,
        canReadMedia: Boolean,
    ): Boolean = isEnabled && managedCount > 0 && !hasPrivilegedChannel && !canReadMedia

    /**
     * 「接管受限」提醒。
     *
     * 触发路径：扫描开始时发现受限，或本轮确实因为读不到文件而入库失败（见 TakeoverScanEngine）。
     * 限流 6 小时，点开直达权限页的入口在设置页。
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
                durationMs = AppNoticeBus.WARNING_DURATION_MS + 600L,
            ),
        )
        prefs.edit().putLong(KEY_PERMISSION_NOTICE_AT, now).apply()
        PjmLogger.w(TAG, "已弹出「接管受限」应用内提示（缺少所有文件访问且无特权服务）")
    }

    /** 连续读不到相册索引时提醒：不是「没有新文件」，而是接管暂时失效 */
    fun notifyQueryFailure(context: Context) {
        AppNoticeBus.post(
            AppNoticeBus.Notice(
                title = context.getString(R.string.takeover_query_failed_title),
                detail = context.getString(R.string.takeover_query_failed_text),
                tone = AppNoticeBus.Tone.Warning,
                durationMs = AppNoticeBus.WARNING_DURATION_MS + 400L,
            ),
        )
        PjmLogger.w(TAG, "已弹出「接管暂时失效」应用内提示")
    }
}
