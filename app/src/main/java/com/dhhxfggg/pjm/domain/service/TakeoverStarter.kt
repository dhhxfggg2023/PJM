package com.dhhxfggg.pjm.domain.service

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.data.db.ManagedAppDao
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.launch

/**
 * 接管服务的启动/停止开关。
 *
 * 为什么要一个独立的启动器：服务需要在三个地方被拉起 ——
 * Application 冷启动、开机广播、设置页增删应用；而这三个地方都没有 ViewModel，
 * 只能靠 Hilt EntryPoint 自己拿 DAO 判断「有没有被接管的应用」。
 *
 * 判断规则：列表为空就不启动（否则会常驻一条毫无意义的通知）。
 */
object TakeoverStarter {
    private const val TAG = "TakeoverStarter"

    /** JobScheduler 任务 id（固定值，只用于「有没有登记过」判断） */
    private const val JOB_ID = 4201
    private const val JOB_INTERVAL_MS = 15L * 60 * 1000
    private const val JOB_FLEX_MS = 5L * 60 * 1000

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface TakeoverEntryPoint {
        fun managedAppDao(): ManagedAppDao
    }

    /**
     * 无条件启动（调用方已确认列表非空）。
     *
     * @param knownCount 调用方刚查到的应用数量，写进缓存供前台服务的通知文案使用；
     *   -1 表示调用方不知道（例如开机广播），沿用上次缓存
     */
    fun start(
        context: Context,
        knownCount: Int = -1,
    ): Boolean {
        if (knownCount >= 0) TakeoverPrefs.setManagedCount(context, knownCount)
        if (!TakeoverPrefs.isEnabled(context)) {
            PjmLogger.i(TAG, "接管总开关已关闭，不启动服务")
            return false
        }
        // 兜底 Job 必须独立于前台服务启动：ROM 拒绝后台 FGS 时若把登记放在同一个
        // try 里，唯一的 15 分钟兜底也会一并丢失，接管再也不会自愈。
        scheduleBackgroundJob(context)
        return try {
            ContextCompat.startForegroundService(context, Intent(context, TakeoverService::class.java))
            PjmLogger.i(TAG, "请求启动接管服务（应用数=" + TakeoverPrefs.managedCount(context) + "）")
            true
        } catch (t: Throwable) {
            // Android 12+ 后台限制不允许启动前台服务时会抛这个 —— 不崩溃，等用户下次打开 App 再拉起。
            // 返回值让调用方（尤其是开机广播）能把这个失败**记下来**，而不是只留一行日志。
            PjmLogger.w(TAG, "接管服务启动失败: " + t.javaClass.simpleName + ": " + t.message)
            false
        }
    }

    /**
     * 开机广播专用入口：在 onReceive 的同步路径上完成「决定 + 启动」。
     *
     * 触发路径：[TakeoverBootReceiver] → 这里 → [start]。
     * 为什么不复用 [startIfEnabled]：那个函数把 DB 查询和启动一起丢进后台协程，
     * 广播返回后进程随时可能被降权回收，startForegroundService 就会在错误的时机被调用
     * （Android 12+ 直接抛 ForegroundServiceStartNotAllowedException），而失败被静默吞掉。
     *
     * 这里刻意**不**查 Room（onReceive 里做主线程 DB 查询会卡住甚至抛异常），
     * 只用 [TakeoverPrefs] 里缓存的开关与数量快速判定：列表是否为空由「上次缓存的数量 > 0」代表，
     * 真正的权威列表由服务启动后再核对（服务发现为空会自己停掉）。
     */
    fun startOnBoot(context: Context) {
        val appContext = context.applicationContext
        if (!TakeoverPrefs.isEnabled(appContext)) {
            PjmLogger.i(TAG, "开机：接管总开关已关闭，不启动服务")
            return
        }
        val count = TakeoverPrefs.managedCount(appContext)
        if (count <= 0) {
            PjmLogger.i(TAG, "开机：缓存里没有被接管的应用，跳过启动（用户打开 App 后由 Application 兜底）")
            return
        }
        if (start(appContext, count)) {
            TakeoverPrefs.clearBootFailure(appContext)
        } else {
            // 记账而不是静默：设置页据此显示「重启后接管没能自己起来」。
            TakeoverPrefs.recordBootFailure(appContext, "startForegroundService 被系统拒绝（后台启动限制）")
            TakeoverPrefs.setRestricted(appContext, TakeoverNotifications.isRestricted(appContext))
            PjmLogger.w(TAG, "开机：前台服务启动被拒绝，已记录一次开机自启失败")
        }
    }

    /** 停止（用户移除全部应用时调用） */
    fun stop(context: Context) {
        try {
            context.stopService(Intent(context, TakeoverService::class.java))
            cancelBackgroundJob(context)
        } catch (t: Throwable) {
            PjmLogger.w(TAG, "接管服务停止失败: ${t.message}")
        }
    }

    /**
     * 15 分钟一次的兜底任务（系统允许的最小周期）。
     * 已存在则不重复登记；persisted=true 让它跨重启保留（RECEIVE_BOOT_COMPLETED 已声明）。
     */
    private fun scheduleBackgroundJob(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job =
            JobInfo
                .Builder(JOB_ID, ComponentName(context, TakeoverJobService::class.java))
                .setPeriodic(JOB_INTERVAL_MS, JOB_FLEX_MS)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .build()
        runCatching { scheduler.schedule(job) }
            .onFailure { e -> PjmLogger.w(TAG, "兜底任务登记失败: ${e.message}") }
    }

    private fun cancelBackgroundJob(context: Context) {
        runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
    }

    /**
     * 按当前列表决定是否启动（Application 冷启动 / 开机广播）。
     * 查询放到后台线程，避免拖慢冷启动。
     */
    fun startIfEnabled(context: Context) {
        val appContext = context.applicationContext
        MainApplication.applicationScope.launch {
            runCatching {
                val dao =
                    EntryPointAccessors
                        .fromApplication(appContext, TakeoverEntryPoint::class.java)
                        .managedAppDao()
                val count = dao.count()
                if (count > 0 && TakeoverPrefs.isEnabled(appContext)) start(appContext, count)
            }.onFailure { e -> PjmLogger.w(TAG, "读取被接管应用列表失败: ${e.message}") }
        }
    }
}
