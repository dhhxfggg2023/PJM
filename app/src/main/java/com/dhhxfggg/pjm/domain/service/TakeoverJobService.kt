package com.dhhxfggg.pjm.domain.service

import android.app.job.JobParameters
import android.app.job.JobService
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ManagedAppDao
import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * 后台兜底任务（JobScheduler，15 分钟一次）。
 *
 * 关键设计：**自己跑扫描**，不依赖任何前台服务。
 * 进程被系统回收后，这个 Job 被唤醒时会创建进程（Application.onCreate 随之执行、
 * 进程内观察者 [TakeoverWatcher] 重新注册），但唤醒太晚时不该再等它 ——
 * 所以这里直接在本进程里跑一轮「媒体库 + 目录」扫描，把该做的事立刻做掉。
 *
 * 任务时限是十分钟，扫描本身按单轮 50 个文件 + 目录水位推进，足够在时限内收尾。
 */
@AndroidEntryPoint
class TakeoverJobService : JobService() {
    @Inject
    lateinit var managedAppDao: ManagedAppDao

    @Inject
    lateinit var takeoverJobDao: TakeoverJobDao

    @Inject
    lateinit var fileDao: FileDao

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 当前这一轮的扫描（onStopJob 要能取消它） */
    private var scanJob: Job? = null

    /**
     * 系统是否已经要求停止本次任务。
     *
     * 每个 JobParameters 独立记录停止请求，避免旧 job 被 onStopJob 标记后，新 job 重置全局标志，
     * 旧协程 finally 反而用旧 params 调 jobFinished，误把新任务当成已完成。
     * 但若协程是被别的路径取消（onDestroy / scope.cancel），jobFinished 仍必须调用，
     * 否则系统会一直认为任务在跑，直到它自己的超时兜底。
     */
    private val stopRequested = ConcurrentHashMap<JobParameters, Boolean>()

    override fun onStartJob(params: JobParameters?): Boolean {
        if (!TakeoverPrefs.isEnabled(this)) {
            PjmLogger.i(TAG, "接管总开关已关闭，跳过定时扫描")
            jobFinished(params, false)
            return false
        }
        val currentParams = params
        if (currentParams != null) stopRequested.remove(currentParams)
        PjmLogger.i(TAG, "定时任务触发，直接执行一轮接管扫描")
        // 兜底唤醒的进程可能刚创建、观察者还没注册（或已被回收过一次），
        // 这里顺手确保它活着：两处都是幂等的，已在跑时不做任何事。
        runCatching { TakeoverWatcher.start(this) }
            .onFailure { e -> PjmLogger.w(TAG, "启动接管观察者失败: ${e.message}") }
        scanJob =
            scope.launch {
                try {
                    // 一轮最多 50（媒体）+ 50（目录）个文件，剩下的必须在这里续跑 ——
                    // 任务本身 15 分钟才被唤醒一次，不续跑就等于"这一批文件要等下次唤醒"。
                    // 每次循环开头检查 isActive：onStopJob 取消协程后立刻收尾，
                    // 不会再多跑一整轮存储 IO。
                    var rounds = 0
                    while (isActive && rounds < MAX_ROUNDS_PER_JOB) {
                        val outcome =
                            TakeoverScanEngine.scanOnce(
                                context = this@TakeoverJobService,
                                managedAppDao = managedAppDao,
                                takeoverJobDao = takeoverJobDao,
                                fileDao = fileDao,
                                doSweep = true,
                            )
                        rounds++
                        // 每次唤醒至少留下一次「扫描过」的痕迹：
                        // 设置页靠它判断后台到底还在不在跑。
                        TakeoverPrefs.markScan(this@TakeoverJobService)
                        TakeoverPrefs.markTick(this@TakeoverJobService, expectedGapMs = TakeoverStarter.JOB_INTERVAL_MS)
                        if (!outcome.budgetExhausted) break
                        PjmLogger.i(TAG, "兜底任务第 " + rounds + " 轮用尽预算（已处理 " + outcome.handled + " 个），继续下一轮")
                    }
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    PjmLogger.e(TAG, "兜底扫描失败", e as? Exception)
                } finally {
                    if (currentParams != null) {
                        if (stopRequested.remove(currentParams) != true) jobFinished(currentParams, false)
                    }
                }
            }
        // 返回 true：工作仍在继续，完成后再调 jobFinished
        return true
    }

    /**
     * 返回 true 表示希望系统重排下一轮；同时必须真的取消在跑的扫描 ——
     * 只 return true 的话当前轮会继续在后台跑，系统下一轮唤醒时两轮并发扫同一批文件
     * （重复入库 / 争抢删原文件）。
     */
    override fun onStopJob(params: JobParameters?): Boolean {
        PjmLogger.i(TAG, "系统要求停止定时扫描，取消当前轮次")
        if (params != null) stopRequested[params] = true
        scanJob?.cancel()
        scanJob = null
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TakeoverJobService"

        /**
         * 一次唤醒里最多连跑几轮。
         *
         * 任务时限是 10 分钟，单轮最多 100 个文件；没有这个上限时，一个持续写入的目录
         * 会让任务一直在"续跑"里循环到系统强杀。4 轮（约 400 个文件）足够覆盖一次爆发，
         * 剩下的交给下一次 15 分钟唤醒。
         */
        private const val MAX_ROUNDS_PER_JOB = 4
    }
}
