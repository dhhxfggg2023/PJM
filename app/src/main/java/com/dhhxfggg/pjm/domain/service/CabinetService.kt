package com.dhhxfggg.pjm.domain.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.IntentCompat
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.IngestionStatus
import com.dhhxfggg.pjm.domain.util.OperationQueue
import com.dhhxfggg.pjm.domain.util.OperationResult
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ProgressChains
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * 资源柜的长任务执行者：批量入库与批量加密/混淆。
 *
 * ### 为什么它不再是前台服务
 * 前台服务必须常驻一条系统通知，而系统会把该通知的渠道重要性从 MIN 强制提升到
 * LOW —— 也就是说「前台服务 + 不显示通知」在 Android 上做不到（详见
 * [TakeoverWatcher] 与 [AudioPlaybackService] 里的同类说明）。
 * 用户要求**通知栏里一条 PJM 的通知都不要**，因此这里放弃前台身份。
 *
 * 进度不再进通知栏：应用内的 [com.dhhxfggg.pjm.ui.component.GlobalProgressHost]
 * 已经在顶部显示每个并行任务的进度卡与取消按钮，那才是唯一该有的进度入口。
 *
 * ### 这个取舍的代价（诚实记录）
 * 后台服务没有前台身份，应用退到后台后可能被系统回收，正在进行的导入会中断。
 * 数据是安全的：入库走「临时文件 → 完成才落库」，中断只会留下临时文件
 * （下次启动由 `CabinetManager.cleanupStaleTempFiles` 清掉），
 * 资源柜不会被写坏，用户的原始文件也不会被动。
 * 也就是说最坏结果只是「这次没导完，需要重新导入一次」。
 */
@AndroidEntryPoint
class CabinetService : Service() {
    @Inject
    lateinit var repository: FileRepository

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 每个 taskId 一个独立 Job。
     * 不能只留一个 currentJob：入库与加密会并行，共用一份 Job 时后到的任务会 cancel 掉
     * 先跑的那个；先结束的任务 stopSelf() 还会把仍在跑的任务一起带走。
     */
    private val jobs = ConcurrentHashMap<String, Job>()

    /** 同一 taskId 的 FIFO 待执行队列：多批任务依次执行，不再报「稍后再试」 */
    private val pendingQueue = OperationQueue()

    /**
     * 主线程串行化「移除 job + 判空 + 停服」。
     * onStartCommand 也在主线程写 jobs[taskId] = job，两者互斥，
     * 旧任务不会在判空后把主线程刚启动的第二个任务 stop 掉。
     */
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 最近一次 onStartCommand 的 startId（主线程写读），用于 stopSelf(startId) 判断 */
    private var lastStartId = 0

    companion object {
        /** 加密/入库任务进度 id（独立进度条，可与其他任务并行） */
        private const val TASK_ENCRYPT = "encrypt"

        const val ACTION_STORE = "com.dhhxfggg.pjm.ACTION_STORE"
        const val ACTION_ENCRYPT = "com.dhhxfggg.pjm.ACTION_ENCRYPT"

        /** 入库任务进度 id */
        private const val TASK_STORE = "store"

        const val EXTRA_URIS = "extra_uris"
        const val EXTRA_PASSWORD = "extra_password"

        /**
         * Starts the cabinet storage process.
         *
         * 用 `startService` 而不是 `startForegroundService`：不打算进前台，
         * 还调 startForegroundService 会在 5 秒内等不到 startForeground 而被系统判死。
         * 调用方都在界面里（用户刚选完文件），此时应用处于前台，后台启动限制不适用。
         */
        fun startStore(
            context: Context,
            uris: List<Uri>,
            password: String? = null,
        ) {
            val intent =
                Intent(context, CabinetService::class.java).apply {
                    action = ACTION_STORE
                    putParcelableArrayListExtra(EXTRA_URIS, ArrayList(uris))
                    putExtra(EXTRA_PASSWORD, password)
                    // 补授 URI 读权限：来源 Activity 结束后权限可能失效，
                    // Service 长任务中途读会 SecurityException。物化副本后虽不再依赖 provider，
                    // 但拷贝发生在 Service 里，这一步仍需权限。
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            context.startService(intent)
        }

        /**
         * Starts the cabinet encryption/packing process.
         */
        fun startEncrypt(
            context: Context,
            uris: List<Uri>,
        ) {
            val intent =
                Intent(context, CabinetService::class.java).apply {
                    action = ACTION_ENCRYPT
                    putParcelableArrayListExtra(EXTRA_URIS, ArrayList(uris))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            context.startService(intent)
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        lastStartId = startId
        val uris = IntentCompat.getParcelableArrayListExtra(intent, EXTRA_URIS, Uri::class.java) ?: emptyList()
        val password = intent.getStringExtra(EXTRA_PASSWORD)

        // 每个 taskId 一个独立 Job：入库与加密可以真正并行，互不取消。
        val taskId = if (action == ACTION_ENCRYPT) TASK_ENCRYPT else TASK_STORE

        val enqueueBody = { launchTask(action, uris, password, startId) }
        if (!CabinetManager.tryBeginOperation(taskId)) {
            PjmLogger.i("CabinetService", "Queued operation, taskId=" + taskId + ", pending=" + (pendingQueue.pendingCount(taskId) + 1))
            pendingQueue.enqueue(taskId, enqueueBody)
            mainHandler.post { stopSelf(startId) }
            return START_NOT_STICKY
        }
        // 占位成功时先检查有没有更早排队的请求，严格按到达顺序执行
        pendingQueue.takeNextIfAny(taskId)?.let { earlier ->
            earlier.invoke()
            mainHandler.post { stopSelf(startId) }
            return START_NOT_STICKY
        }

        launchTask(action, uris, password, startId)
        return START_NOT_STICKY
    }

    private fun launchTask(
        action: String,
        uris: List<Uri>,
        password: String?,
        startId: Int,
    ) {
        val taskId = if (action == ACTION_ENCRYPT) TASK_ENCRYPT else TASK_STORE
        val job =
            serviceScope.launch(start = CoroutineStart.LAZY) {
                // 进度卡取消走 CabinetTasks.requestCancelTask：只有登记了 Job 才能真正取消
                // 正在进行的写盘/解压，而不是等每个 URI 自己检查标志。
                CabinetManager.registerTaskJob(taskId, currentCoroutineContext()[Job])
                try {
                    when (action) {
                        ACTION_STORE -> {
                            val summary =
                                repository.storeFiles(
                                    uris = uris,
                                    password = password,
                                    // 入库引擎自己按阶段边界更新顶部横幅（含 150ms 文案节流），
                                    // 这里不再用整数百分比二次覆盖，避免精度丢失与阶段信息被冲掉。
                                    onStatus = {},
                                    onProgress = {},
                                    onUnsupported = { _, _ -> },
                                )
                            // 整批都在等密码输入时**不发** OperationResult.Success：
                            // 否则一边弹密码框要密码，一边弹绿色「导入完成：成功 0 · 跳过 0」，自相矛盾。
                            if (IngestionStatus.shouldNotifyStoreSuccess(summary)) {
                                CabinetManager.notifyResult(
                                    OperationResult.Success(
                                        action = ACTION_STORE,
                                        uris = if (!CabinetManager.isTaskCancelled(taskId) && summary.imported > 0) summary.deletableUris else emptyList(),
                                        imported = summary.imported,
                                        skipped = summary.skipped,
                                        failed = summary.failed,
                                    ),
                                )
                            }
                        }
                        ACTION_ENCRYPT -> {
                            CabinetManager.updateProgress(0f, getString(R.string.status_encrypting), taskId = TASK_ENCRYPT, stages = ProgressChains.ENCRYPT)
                            val volumes =
                                repository
                                    .packAndEncrypt(uris) { progress ->
                                        CabinetManager.updateProgress(progress, getString(R.string.status_encrypting), taskId = TASK_ENCRYPT, stages = ProgressChains.ENCRYPT)
                                    }.getOrThrow()
                            CabinetManager.updateProgress(1f, getString(R.string.status_encrypt_success), taskId = TASK_ENCRYPT, stages = ProgressChains.ENCRYPT)
                            CabinetManager.notifyResult(
                                OperationResult.Success(
                                    action = ACTION_ENCRYPT,
                                    uris = uris,
                                    volumes = volumes,
                                ),
                            )
                        }
                    }
                    delay(500.milliseconds) // Brief delay to ensure UI consistency
                } catch (e: CancellationException) {
                    PjmLogger.i("CabinetService", "Task cancelled: " + taskId)
                    withContext(NonCancellable) {
                        CabinetManager.notifyResult(
                            OperationResult.Error(action, getString(R.string.toast_operation_cancelled), cancelled = true),
                        )
                    }
                } catch (e: Exception) {
                    PjmLogger.e("CabinetService", "Task failed", e)
                    // 文案走资源：中文系统上不再混排英文（异常无 message 时退回通用「读取失败」）
                    val reason = e.message?.takeIf { it.isNotBlank() }
                    val errorText =
                        reason?.let { getString(R.string.error_processing_failed, it) }
                            ?: getString(R.string.error_read_failed)
                    val stages = if (action == ACTION_ENCRYPT) ProgressChains.ENCRYPT else ProgressChains.INGESTION
                    CabinetManager.updateProgress(0f, errorText, taskId = taskId, isError = true, stages = stages)
                    CabinetManager.notifyResult(OperationResult.Error(action, errorText))
                    delay(2.seconds)
                } finally {
                    CabinetManager.clearProgress(taskId)
                    CabinetManager.endOperation(taskId)
                    // 移除 job / 判空 / 停服必须回到主线程串行执行，
                    // 与 onStartCommand 里的 jobs[taskId] = job 互斥；否则旧任务在
                    // 判空之后才 stopSelf()，会把主线程刚启动的并发任务一起杀掉。
                    mainHandler.post {
                        jobs.remove(taskId)
                        // 释放占位后启动队列中的下一条（占位由 takeNextIfAny 的调用方重新抢）
                        pendingQueue.takeNextIfAny(taskId)?.let { next ->
                            if (CabinetManager.tryBeginOperation(taskId)) next.invoke()
                        }
                        if (jobs.isEmpty()) {
                            // 带最新 startId：AMS 若已收到更新的 start 请求就拒绝停止，
                            // 覆盖「start 已排队但 onStartCommand 还没执行」的窗口，
                            // 又不会像无参 stopSelf() 那样白白停掉正在等待启动的任务。
                            stopSelf(lastStartId)
                        }
                    }
                }
            }
        jobs[taskId] = job
        job.start()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
