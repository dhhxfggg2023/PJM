package com.dhhxfggg.pjm.domain.service

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import com.dhhxfggg.pjm.data.db.ManagedAppDao
import com.dhhxfggg.pjm.domain.util.AppBackgroundScope
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.launch

/**
 * 接管观察者的启动/停止开关。
 *
 * 需要在四个地方被拉起 —— Application 冷启动、开机广播、设置页增删应用/开关、
 * JobService 每次唤醒；这些地方都没有 ViewModel，只能靠 Hilt EntryPoint 自己拿 DAO
 * 判断「有没有被接管的应用」。
 *
 * 判断规则：列表为空就不启动。以前这条规则是为了「别常驻一条毫无意义的通知」；
 * 现在观察者不再产生任何通知，但它仍要跑扫描，空列表时纯属白耗电。
 *
 * ### 为什么不再有前台服务
 * 前台服务必须带一条系统通知，而且系统会把通知渠道重要性从 MIN 强制提到 LOW
 * （见 [TakeoverWatcher] 的说明）。用户要求**任何状态下都不出现系统通知**，
 * 所以只能放弃前台身份，用「进程内观察者 + JobScheduler 兜底」。
 */
object TakeoverStarter {
    private const val TAG = "TakeoverStarter"

    /** JobScheduler 任务 id（固定值，只用于「有没有登记过」判断） */
    private const val JOB_ID = 4201
    internal const val JOB_INTERVAL_MS = 15L * 60 * 1000
    private const val JOB_FLEX_MS = 5L * 60 * 1000

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface TakeoverEntryPoint {
        fun managedAppDao(): ManagedAppDao
    }

    /**
     * 无条件启动（调用方已确认列表非空）。
     *
     * @param knownCount 调用方刚查到的应用数量，写进缓存供设置页与扫描文案使用；
     *   -1 表示调用方不知道（例如开机广播），沿用上次缓存
     */
    fun start(
        context: Context,
        knownCount: Int = -1,
    ): Boolean {
        if (knownCount >= 0) TakeoverPrefs.setManagedCount(context, knownCount)
        if (!TakeoverPrefs.isEnabled(context)) {
            PjmLogger.i(TAG, "接管总开关已关闭，不启动观察者")
            return false
        }
        // 兜底 Job 必须独立启动：观察者随进程生灭，进程被回收后只有这个 Job 能把
        // 它重新拉起来（Job 唤醒 → 进程创建 → Application.onCreate 再启动观察者）。
        scheduleBackgroundJob(context)
        // 观察者是纯进程内对象，没有「后台启动被拒」这回事，start 不会失败
        TakeoverWatcher.start(context)
        PjmLogger.i(TAG, "已启动接管观察者（应用数=" + TakeoverPrefs.managedCount(context) + "）")
        return true
    }

    /**
     * 开机广播专用入口。
     *
     * 以前必须在 onReceive 的同步路径上完成「决定 + startForegroundService」，
     * 因为 Android 12+ 会拒绝迟到的后台前台服务启动；现在只是登记 Job + 启动进程内观察者，
     * 没有启动限制，失败也不会让系统杀进程。DB 数量仍用缓存值快速判断，
     * 真正的权威列表由观察者启动后核对（为空会自己停掉）。
     */
    fun startOnBoot(context: Context) {
        val appContext = context.applicationContext
        if (!TakeoverPrefs.isEnabled(appContext)) {
            PjmLogger.i(TAG, "开机：接管总开关已关闭，不启动观察者")
            return
        }
        val count = TakeoverPrefs.managedCount(appContext)
        if (count <= 0) {
            PjmLogger.i(TAG, "开机：缓存里没有被接管的应用，跳过启动（由 Application 兜底）")
            return
        }
        start(appContext, count)
        TakeoverPrefs.clearBootFailure(appContext)
    }

    /** 停止（用户移除全部应用或关掉总开关时调用） */
    fun stop(context: Context) {
        try {
            TakeoverWatcher.stop(context)
            cancelBackgroundJob(context)
        } catch (t: Throwable) {
            PjmLogger.w(TAG, "接管观察者停止失败: ${t.message}")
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
        AppBackgroundScope.scope.launch {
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
