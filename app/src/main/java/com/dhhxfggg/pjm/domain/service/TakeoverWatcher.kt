package com.dhhxfggg.pjm.domain.service

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ManagedAppDao
import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.domain.util.AppBackgroundScope
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

/**
 * 「应用接管」的进程内观察者：MediaStore 一有变化就立刻扫一轮。
 *
 * ### 为什么不用前台服务
 * 前台服务要靠常驻通知换进程保活，而用户要的是**任何状态下都不要出现系统通知**，
 * 这一点在 Android 上做不到：
 * `NotificationManagerService` 在投递前台服务通知时，会把渠道重要性从
 * `IMPORTANCE_MIN` / `IMPORTANCE_NONE` **强制提升到 `IMPORTANCE_LOW`**
 * （除非用户手动锁过该渠道的重要性）。也就是说「前台服务但不显示通知」
 * 不是配置问题，是系统不允许。
 *
 * 所以这里改成纯进程内观察者：
 * 1. ContentObserver —— 进程活着时，相册/下载一有变化就立即触发（用户刚存完文件
 *    通常马上会看 PJM，进程还在，这一段是真正的「即时接管」）；
 * 2. [TakeoverJobService] —— 进程被回收后由 JobScheduler 每 15 分钟唤醒一次，
 *    唤醒时 Application 会重新创建、本观察者随之重新注册。
 *
 * 代价是进程彻底死掉的那段时间内不会秒级触发，最多晚一次心跳。这是
 * 「零系统通知」必然要付的代价 —— 保活与静默不可兼得，用户选静默。
 */
object TakeoverWatcher {
    private const val TAG = "TakeoverWatcher"

    /** 回调合并窗口：相机连拍/多选保存会在几百毫秒内连续触发多次 */
    private const val DEBOUNCE_MS = 1500L

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WatcherEntryPoint {
        fun managedAppDao(): ManagedAppDao

        fun takeoverJobDao(): TakeoverJobDao

        fun fileDao(): FileDao
    }

    /** 保护下面几个字段：start/stop 可能来自主线程与 JobService 的协程线程 */
    private val lock = Any()

    private var observer: ContentObserver? = null
    private var watchJob: Job? = null

    /**
     * 相册变化信号：只触发媒体库通道的轻扫描。
     *
     * 用 CONFLATED 合并连拍/多选的多次回调。每次 [start] 都会重建 ——
     * [stop] 会 close 它，关闭后不可再用。
     */
    private var scanSignal: Channel<Unit>? = null

    /**
     * 预算用尽后的目录深扫续跑请求。
     *
     * 不能塞进 [scanSignal]：那是 CONFLATED 通道，紧接着到来的相册回调会覆盖掉
     * 续跑请求，深扫没做完就被丢掉。独立原子标志不会被覆盖，读一次即清空。
     */
    private val sweepFollowup = AtomicBoolean(false)

    /** 同一时刻只允许一轮扫描：ContentObserver 与 JobService 可能撞在一起 */
    private val scanMutex = Mutex()

    /**
     * 启动观察者（幂等）。
     *
     * 调用点：Application 冷启动、[TakeoverJobService] 每次被唤醒、设置页开关/增删应用。
     * 调用方必须已经确认「总开关打开且列表非空」，这里不做业务判断以外的持久化写入。
     */
    fun start(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (watchJob != null) return
            val signal = Channel<Unit>(Channel.CONFLATED)
            scanSignal = signal
            registerMediaObserver(app, signal)
            // 先占位再 launch：协程可能在上面的首轮扫描里就失败并调 [stop]，
            // 那时 stop 会把 watchJob 置空；若赋值发生在 launch 之后，
            // 这个已结束的 Job 又会被写回来，此后 start 在 watchJob != null 处
            // 永久早退，观察者再也起不来。
            val job =
                AppBackgroundScope.scope.launch {
                    PjmLogger.i(TAG, "接管观察者启动（进程内，无系统通知）")
                    // 1) 启动即补扫一轮（含目录深扫）：进程不在时保存的文件要捡回来
                    if (!runScan(app, doSweep = true)) {
                        stop(app)
                        return@launch
                    }
                    // 2) 媒体库变化信号：只跑媒体库通道（频繁，不能深扫目录）
                    while (true) {
                        if (signal.receiveCatching().isClosed) break
                        delay(DEBOUNCE_MS.milliseconds)
                        val doSweep = sweepFollowup.getAndSet(false)
                        if (!runScan(app, doSweep = doSweep)) {
                            stop(app)
                            break
                        }
                    }
                }
            // 协程可能已经自己停掉了：这时不要再把引用写回去。
            // 判断放在锁内，与 stop 的置空互斥。
            if (job.isActive) watchJob = job
        }
    }

    /** 停止观察者并撤掉回调（用户关掉总开关或列表清空时） */
    fun stop(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            unregisterMediaObserver(app)
            // 先取消协程再关通道：否则 receive() 会被 close 唤醒并抛 ClosedReceiveChannelException
            watchJob?.cancel()
            watchJob = null
            scanSignal?.close()
            scanSignal = null
            sweepFollowup.set(false)
        }
    }

    private fun registerMediaObserver(
        app: Context,
        signal: Channel<Unit>,
    ) {
        // API 29 才引入 VOLUME_EXTERNAL 卷名常量：minSdk 24 上退回旧的 "external" 字面量
        val collection =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Files.getContentUri("external")
            }
        val watcher =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                // 相册变化只走媒体库通道（频繁，不能深扫目录）
                override fun onChange(selfChange: Boolean) {
                    signal.trySend(Unit)
                }

                override fun onChange(
                    selfChange: Boolean,
                    uri: Uri?,
                ) {
                    signal.trySend(Unit)
                }
            }
        observer = watcher
        // 个别 ROM 上注册相册观察者会抛 SecurityException，不能让它带走整个观察者
        runCatching { app.contentResolver.registerContentObserver(collection, true, watcher) }
            .onFailure { e -> PjmLogger.w(TAG, "注册相册观察者失败: " + e.message) }
    }

    private fun unregisterMediaObserver(app: Context) {
        observer?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
        observer = null
    }

    /**
     * 跑一轮扫描。
     *
     * @return false 表示应当停止观察者（总开关关了、列表空了），true 表示继续
     */
    private suspend fun runScan(
        app: Context,
        doSweep: Boolean,
    ): Boolean =
        scanMutex.withLock {
            try {
                if (!TakeoverPrefs.isEnabled(app)) {
                    PjmLogger.i(TAG, "接管总开关已关闭，停止观察者")
                    return@withLock false
                }
                val entry = EntryPointAccessors.fromApplication(app, WatcherEntryPoint::class.java)
                val managed = entry.managedAppDao().getAll()
                TakeoverPrefs.setManagedCount(app, managed.size)
                if (managed.isEmpty()) {
                    PjmLogger.i(TAG, "没有需要接管的应用，停止观察者")
                    return@withLock false
                }
                // 深扫一轮本来就少，记 I；相册一变就打一次的那种记 D，别把日志刷爆
                if (doSweep) {
                    PjmLogger.i(TAG, "触发扫描: doSweep=true, 应用数=" + managed.size)
                } else {
                    PjmLogger.d(TAG, "触发扫描: doSweep=false, 应用数=" + managed.size)
                }
                val outcome =
                    TakeoverScanEngine.scanOnce(
                        context = app,
                        managedAppDao = entry.managedAppDao(),
                        takeoverJobDao = entry.takeoverJobDao(),
                        fileDao = entry.fileDao(),
                        doSweep = doSweep,
                    )
                // 记下「上一次真的扫过」的时刻：设置页据此显示后台到底有没有在跑。
                // 写在扫描之后而不是之前 —— 中途崩溃的那一轮不该被当成已扫过。
                TakeoverPrefs.markScan(app)
                TakeoverPrefs.markTick(app)
                if (outcome.budgetExhausted) {
                    // 本轮用完预算：立刻续跑一轮，而不是等下一次相册变化或 15 分钟心跳。
                    // 只要有一轮用尽预算（含目录深扫）就置位，续跑时一定带上 doSweep=true。
                    if (doSweep) sweepFollowup.set(true)
                    scanSignal?.trySend(Unit)
                    PjmLogger.i(TAG, "本轮用尽处理预算（已处理 " + outcome.handled + " 个），已排队续跑一轮")
                }
                true
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                PjmLogger.e(TAG, "接管扫描失败: " + e.javaClass.simpleName + ": " + e.message, e as? Exception)
                true
            }
        }
}
