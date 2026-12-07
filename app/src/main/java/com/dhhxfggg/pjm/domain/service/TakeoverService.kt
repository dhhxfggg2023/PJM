package com.dhhxfggg.pjm.domain.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.dhhxfggg.pjm.MainActivity
import com.dhhxfggg.pjm.R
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

/**
 * 「应用接管」的常驻观察者（前台服务）。扫描逻辑在 [TakeoverScanEngine]，
 * 这里只负责：进程别被回收、MediaStore 一有变化就触发一轮、定时兜底。
 *
 * 两条触发通道：
 * 1. ContentObserver（相册/下载一有变化就回调）→ 只跑媒体库扫描；
 * 2. 定时器（3 分钟）→ 媒体库扫描 + 目录扫描（不写媒体库的应用也能被捡到）。
 *
 * 另外 JobScheduler 还有一条独立兜底（[TakeoverJobService]）：ROM 冻结后台进程时，
 * 它会在自己进程里直接跑同一套扫描，不依赖本服务能否被拉起。
 */
@AndroidEntryPoint
class TakeoverService : Service() {
    @Inject
    lateinit var managedAppDao: ManagedAppDao

    @Inject
    lateinit var takeoverJobDao: TakeoverJobDao

    @Inject
    lateinit var fileDao: FileDao

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observer: ContentObserver? = null
    private var scanJob: Job? = null

    /** 停服要回到主线程串行执行（与 onStartCommand 的 startForeground 互斥） */
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastStartId = 0

    /**
     * 相册变化信号：只触发媒体库通道的轻扫描，用 CONFLATED 合并连拍/多选的多次回调。
     */
    private val scanSignal = Channel<Unit>(Channel.CONFLATED)

    /**
     * 预算用尽后的目录深扫续跑请求。
     *
     * 不能塞进 [scanSignal]：那是 CONFLATED 通道，紧接着到来的相册回调（false）会
     * 覆盖掉续跑请求（true），深扫没做完就被推到下次心跳。独立的原子标志不会被覆盖，
     * 且天然合并多次续跑请求，读一次即清空。
     */
    private val sweepFollowup = AtomicBoolean(false)

    private val scanMutex = Mutex()
    private var lastNotifiedAppCount: Int = -1

    /**
     * 当前是否处于前台服务态（通知在通知栏上）。
     *
     * 接管大部分时间是**空闲**的（用户没在存文件），而前台服务的通知会一直占着通知栏 ——
     * 那正是用户抱怨的「老是有一个通知」。所以这里按需切换：
     *  - 空闲：撤下通知，服务降级为普通后台服务（ContentObserver 照常工作）
     *  - 有扫描：恢复到前台，避免扫描途中被回收
     *
     * 误判的代价是不对称的：空闲时多留一会儿前台只是多一条通知（可感知的骚扰），
     * 忙时误退后台则可能扫描到一半被回收（由 JobService 兜底，但会延迟）。
     * 所以只在「确实没有任何待处理工作」时才撤离。
     */
    @Volatile
    private var isForeground = false

    companion object {
        private const val TAG = "TakeoverService"

        /** 回调合并窗口：相机连拍/多选保存会在几百毫秒内连续触发多次 */
        private const val DEBOUNCE_MS = 1500L

        /** 定时兜底的基础间隔：目录深扫不便宜，3 分钟一次足够 */
        private const val TICK_MS = 180_000L

        /**
         * 空闲时的最长兜底间隔：连续几轮一个文件都没扫到就逐步拉长到 15 分钟。
         * 手机上「没人在用」的时间占绝大多数，一直 3 分钟醒一次纯属白耗电。
         */
        private const val TICK_IDLE_MAX_MS = 900_000L
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        lastStartId = startId
        TakeoverNotifications.ensureChannels(this)
        PjmLogger.i(
            TAG,
            "接管服务启动: 应用数=" +
                TakeoverPrefs.managedCount(this) +
                ", 后台白名单=" +
                TakeoverBackgroundPermission.isExempt(this),
        )
        startForegroundWithNotification()
        if (scanJob == null) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                PjmLogger.w(TAG, "系统低于 Android 10，应用接管不生效")
                stopSelf()
                return START_NOT_STICKY
            }
            startWatching()
        }
        return START_STICKY
    }

    private fun startForegroundWithNotification() {
        // 通知文案用上次扫描缓存的数量：onStartCommand 在主线程，不能查 Room。
        // 缓存为 0 才说明列表真的空，已接管时绝不能显示「等待选择应用」。
        // 通知在主线程构建，isRestricted 只读内存态（权限开关 + 特权服务 StateFlow），不阻塞主线程；
        // 权限受限时文案改为「接管受限」，让用户看得出后台读不到文件。
        TakeoverPrefs.setRestricted(this, TakeoverNotifications.isRestricted(this))
        val cachedCount = TakeoverPrefs.managedCount(this)
        lastNotifiedAppCount = cachedCount
        val notification = buildServiceNotification(appCount = cachedCount)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                TakeoverNotifications.NOTIFICATION_ID_SERVICE,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(TakeoverNotifications.NOTIFICATION_ID_SERVICE, notification)
        }
        // 平台要求 startForegroundService 之后必须尽快调用 startForeground，否则杀进程。
        // 所以启动时先立起前台（这一步不能省），等第一轮扫描跑完由 runScan 撤下。
        isForeground = true
    }

    private fun startWatching() {
        // API 29 才引入 VOLUME_EXTERNAL 卷名常量：minSdk 24 上退回旧的 "external" 字面量
        val collection =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Files.getContentUri("external")
            }
        val watcher =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                // 相册变化只走媒体库通道（频繁，不能深扫目录），所以这里固定 false
                override fun onChange(selfChange: Boolean) {
                    scanSignal.trySend(Unit)
                }

                override fun onChange(
                    selfChange: Boolean,
                    uri: Uri?,
                ) {
                    scanSignal.trySend(Unit)
                }
            }
        observer = watcher
        // 个别 ROM 上注册相册观察者会抛 SecurityException，不能因为它连定时兜底也停掉
        runCatching { contentResolver.registerContentObserver(collection, true, watcher) }
            .onFailure { e -> PjmLogger.w(TAG, "注册相册观察者失败: " + e.message) }

        scanJob =
            scope.launch {
                // 1) 启动即补扫一轮（含目录），把服务不在时保存的文件找回来
                scanMutex.withLock {
                    runScan(doSweep = true, tickIntervalMs = TICK_MS)
                }
                // 2) 媒体库变化信号：只跑媒体库通道（频繁，不能深扫目录）
                launch {
                    while (true) {
                        // 服务销毁会 close 通道；receiveCatching 不会抛 ClosedReceiveChannelException，
                        // 关闭后直接退出循环，避免在取消竞态里把异常冒泡到默认处理器。
                        if (scanSignal.receiveCatching().isClosed) break
                        delay(DEBOUNCE_MS.milliseconds)
                        // 续跑标志与相册信号分开存，取值后清空，避免被后续回调覆盖。
                        val doSweep = sweepFollowup.getAndSet(false)
                        scanMutex.withLock { runScan(doSweep = doSweep) }
                    }
                }
                // 3) 定时兜底：目录扫描 + 媒体库补扫。
                //    周期自适应：连续几轮没扫到文件 → 3 → 6 → 12 → 15 分钟（上限），
                //    一旦有新文件立刻回到 3 分钟。
                //    熄屏时只查媒体库水位、不做目录深扫 —— 那个时间点没人手动存文件，
                //    真有下载/保存也会走上面的媒体库变化通道，而全盘遍历会白唤醒存储。
                launch {
                    var interval = TICK_MS
                    while (true) {
                        delay(interval.milliseconds)
                        val interactive = isScreenInteractive()
                        val handled =
                            scanMutex.withLock {
                                runScan(doSweep = interactive, tickIntervalMs = interval)
                            }
                        interval =
                            if (handled > 0) {
                                TICK_MS
                            } else {
                                (interval * 2).coerceAtMost(TICK_IDLE_MAX_MS)
                            }
                    }
                }
            }
    }

    /**
     * 跑一轮扫描。
     *
     * @param doSweep 是否同时做目录深扫（熄屏时降级为 false，只走媒体库水位）
     * @param tickIntervalMs 非空表示这一轮是「定时兜底心跳」，值是本轮声明的周期；
     *   心跳记账按它算空档阈值 —— 周期自适应之后固定阈值会把正常空闲误报成被冻结
     * @return 本轮真正处理掉的文件数（0 = 什么都没扫到，可以拉长间隔）
     */
    private suspend fun runScan(
        doSweep: Boolean,
        tickIntervalMs: Long? = null,
    ): Int {
        try {
            if (!TakeoverPrefs.isEnabled(this)) {
                PjmLogger.i(TAG, "接管总开关已关闭，停止服务")
                stopSelfFromWorker()
                return 0
            }
            val managed = managedAppDao.getAll()
            TakeoverPrefs.setManagedCount(this, managed.size)
            val now = System.currentTimeMillis()
            if (tickIntervalMs != null) {
                // 心跳间隔法：进程被冻结/杀死时定时器不走，恢复后第一件事就是发现这个空档。
                // 开关（后台耗电/自启动）改没改，看的就是它 —— 比任何系统标志都直接。
                val lastTick = TakeoverPrefs.lastTickAt(this)
                if (lastTick > 0L) {
                    val gap = now - lastTick
                    // 阈值取「上一次 tick 声明的周期」：空闲会拉长到 15 分钟，
                    // 用固定的 2×3 分钟判，正常空闲就变成了「后台被冻结」
                    val expected = TakeoverPrefs.lastTickGap(this).coerceAtLeast(TICK_MS)
                    // 重启设备也会造成大间隔，那不算「被系统停止」，用开机时长排除
                    if (gap > expected + expected / 2 && SystemClock.elapsedRealtime() >= gap) {
                        TakeoverPrefs.recordBackgroundGap(this, gap - expected)
                        PjmLogger.w(TAG, "后台中断: 距上次心跳 " + gap / 60_000L + " 分钟（被系统冻结或停止）")
                    }
                }
                TakeoverPrefs.markTick(this, now, tickIntervalMs)
            }
            TakeoverPrefs.markScan(this)
            // 深扫一轮本来就少，记 I；相册一变就打一次的那种记 D，别把日志刷爆
            if (doSweep) {
                PjmLogger.i(TAG, "触发扫描: doSweep=true, 应用数=" + managed.size)
            } else {
                PjmLogger.d(TAG, "触发扫描: doSweep=false, 应用数=" + managed.size)
            }
            if (managed.isEmpty()) {
                PjmLogger.i(TAG, "没有需要接管的应用，停止服务")
                stopSelfFromWorker()
                return 0
            }
            // 有活要干：先恢复前台，避免这一轮扫描途中被系统回收。
            // 空闲时这个通知是撤下的（见 enterIdleForegroundState），
            // 所以「扫描期间才有通知」—— 用户看到通知就知道正在处理文件。
            enterBusyForegroundState()
            updateServiceNotification(managed.size)
            val outcome = TakeoverScanEngine.scanOnce(this, managedAppDao, takeoverJobDao, fileDao, doSweep)
            if (outcome.budgetExhausted) {
                // 本轮用完了 SCAN_LIMIT 预算：立刻续跑一轮，而不是等下一次心跳（空闲时已拉长到 15 分钟）。
                // 触发路径：相册一次涌入上百行、或某个应用目录里堆了几千个新文件 ——
                // 及时续跑避免剩余文件等到下一次心跳（空闲时已拉长到 15 分钟）。
                // 只要有一轮用尽预算（含目录深扫）就置位，续跑时一定带上 doSweep=true。
                if (doSweep) sweepFollowup.set(true)
                scanSignal.trySend(Unit)
                PjmLogger.i(TAG, "本轮用尽处理预算（已处理 " + outcome.handled + " 个），已排队续跑一轮")
            } else {
                // 这一轮干完了，且没有续跑：解除前台、撤下通知。
                // 放在这里而不是 finally —— 用尽预算要立刻续跑，那时保持前台更省事
                // （避免「刚撤下又立刻提回前台」的抖动）。
                enterIdleForegroundState()
            }
            return outcome.handled
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            PjmLogger.e(TAG, "接管扫描失败: " + e.javaClass.simpleName + ": " + e.message, e as? Exception)
        }
        return 0
    }

    /**
     * 从后台协程里停服：投递到主线程并带上 startId。
     *
     * IO 协程里直接 `stopSelf()` 会与主线程尚未完成的 onStartCommand/startForeground 竞争：
     * 服务被提前停掉后，新排队的启动请求无人处理。`stopSelf(startId)` 只在没有更新请求时才生效。
     */
    private fun stopSelfFromWorker() {
        val startId = lastStartId
        mainHandler.post { stopSelf(startId) }
    }

    /** 屏幕是否亮着：熄屏时跳过目录深扫，避免在没人用手机时白扫一遍存储 */
    private fun isScreenInteractive(): Boolean = getSystemService(PowerManager::class.java)?.isInteractive ?: true

    private fun buildServiceNotification(appCount: Int): Notification {
        val pendingIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        // 三种文案：列表为空 / 正常接管 / 接管受限（见 startForegroundWithNotification 的说明）
        val text =
            when {
                appCount <= 0 -> getString(R.string.takeover_service_text_idle)
                TakeoverPrefs.isRestricted(this) -> getString(R.string.takeover_service_text_restricted, appCount)
                else -> getString(R.string.takeover_service_text, appCount)
            }
        return NotificationCompat
            .Builder(this, TakeoverNotifications.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.takeover_service_title))
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .build()
    }

    private fun updateServiceNotification(appCount: Int) {
        // 受限状态翻转时也必须刷新文案：用户中途授予「所有文件访问」后不该再显示「接管受限」。
        val restricted = TakeoverNotifications.isRestricted(this)
        if (appCount == lastNotifiedAppCount && TakeoverPrefs.isRestricted(this) == restricted) return
        lastNotifiedAppCount = appCount
        TakeoverPrefs.setRestricted(this, restricted)
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(TakeoverNotifications.NOTIFICATION_ID_SERVICE, buildServiceNotification(appCount)) }
    }

    /**
     * 把通知从通知栏撤下，但**保留服务本身**（降级为普通后台服务）。
     *
     * ### 为什么可以这么做
     * 前台服务的通知是「证明进程在干活」的凭据。接管空闲时（没有正在进行的扫描、
     * 没有待处理文件）本来就不需要保活到那个程度 ——
     * 它的两个触发源都不依赖前台身份：
     *  1. ContentObserver 只要进程活着就能收到回调；
     *  2. JobScheduler 兜底（[TakeoverJobService]）是**独立**的，即使本服务被回收，
     *     15 分钟内仍会自己跑一轮扫描。
     *
     * 所以空闲时撤离前台是安全的：最坏情况是进程被系统回收，
     * 由 JobService 在下一轮把它该做的事补上。
     *
     * ### 什么时候恢复到前台
     * 有实际扫描要跑时（见 [markBusy] / [markIdle]）。
     */
    private fun enterIdleForegroundState() {
        if (!isForeground) return
        isForeground = false
        runCatching {
            // REMOVE：把通知从栏里彻底撤掉（DETACH 会保留通知只是解除绑定）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            PjmLogger.i(TAG, "接管空闲，已撤下常驻通知（服务降级为后台，JobService 兜底）")
        }
    }

    /**
     * 有活要干了：恢复到前台，避免扫描途中被系统回收。
     *
     * 注意：Android 12+ 限制「从后台启动前台服务」。这里不是新起服务 ——
     * 服务已经在跑（可能仍在后台态），`startForeground` 是把它提升回前台，
     * 只要本进程曾被用户带到前台过就不受该限制约束；
     * 万一被拒（抛异常）也只是继续在后台跑，扫描本身不受影响。
     */
    private fun enterBusyForegroundState() {
        if (isForeground) return
        isForeground = true
        runCatching {
            val notification = buildServiceNotification(TakeoverPrefs.managedCount(this))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    TakeoverNotifications.NOTIFICATION_ID_SERVICE,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(TakeoverNotifications.NOTIFICATION_ID_SERVICE, notification)
            }
        }.onFailure {
            PjmLogger.w(TAG, "恢复前台失败（继续后台运行）: ${it.javaClass.simpleName}")
        }
    }

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        PjmLogger.w(TAG, "接管服务超时（type=" + fgsType + "），主动停止")
        stopSelf()
    }

    override fun onDestroy() {
        observer?.let { runCatching { contentResolver.unregisterContentObserver(it) } }
        observer = null
        // 先取消协程再关通道：否则 receive() 会被 close 唤醒并抛 ClosedReceiveChannelException。
        scanJob?.cancel()
        scanSignal.close()
        scope.cancel()
        super.onDestroy()
    }
}
