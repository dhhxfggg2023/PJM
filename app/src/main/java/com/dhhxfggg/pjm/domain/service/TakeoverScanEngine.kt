package com.dhhxfggg.pjm.domain.service

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.edit
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ManagedAppDao
import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.data.model.ManagedAppEntity
import com.dhhxfggg.pjm.data.model.TakeoverJobEntity
import com.dhhxfggg.pjm.data.model.TakeoverStatus
import com.dhhxfggg.pjm.domain.shizuku.ShizukuBridge
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.IngestionEngine
import com.dhhxfggg.pjm.domain.util.IngestionSkipPolicy
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.TakeoverIdentity
import com.dhhxfggg.pjm.domain.util.TakeoverImportTaskId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 应用接管的扫描引擎（无状态单例，所有进度落 SharedPreferences）。
 *
 * 抽出来的原因：现在有**两条**执行路径都要跑同一套扫描 ——
 * 1. 进程内观察者（App 进程活着时，相册一有变化就秒级响应）；
 * 2. JobScheduler 兜底任务（进程被回收后，15 分钟一次的唤醒机会）。
 *
 * 若把扫描逻辑留在任何一方里，另一方就得依赖它 —— 而进程内观察者随进程生灭，
 * 兜底任务却要在进程刚被创建时也能跑。抽成无状态引擎后两边共用同一套逻辑，
 * 且都不依赖前台服务（本项目已不再使用前台服务，见 TakeoverWatcher 的说明）。
 */
object TakeoverScanEngine {
    private const val TAG = "TakeoverScan"

    // 互斥必须在 Engine（object 单例）层：两条执行路径同处主进程，
    // 两条执行路径 —— TakeoverWatcher 的进程内观察者与 TakeoverJobService 的 JobScheduler 兜底 ——
    // 却各自持有 Service 实例，只在 Service 内加 Mutex 兜底任务不共享，
    // 并发时双方读到同一水位、各自导入同一文件（两个 UUID 副本）并争抢删原文件。
    private val scanMutex = kotlinx.coroutines.sync.Mutex()

    const val PREFS_NAME = "pjm_takeover_state"
    const val KEY_LAST_ID = "last_seen_id"
    const val KEY_LAST_SWEEP = "last_sweep_ms"

    /**
     * 一轮扫描真正处理（入库 + 删原文件）的文件数上限。
     *
     * 触发路径：MediaStore 的 ContentObserver 对一次保存会回调多次，聊天软件一次能落几十张图；
     * 目录深扫是 `walkTopDown()` 全量遍历，同样需要上限：
     * 一个上万文件的目录会把这一轮拖到分钟级，期间系统给的 10 分钟时限到点、
     * `onStopJob` 取消协程也打断不了它。现在两条通道各自最多处理 SCAN_LIMIT 个，
     * 超出的部分原样留给下一轮（媒体通道靠水位、目录深扫靠不推进目录水位）。
     */
    private const val SCAN_LIMIT = 50

    /**
     * 同一个文件入库失败后最多自动重试的轮数。
     *
     * 触发路径：入库失败时水位线**不推进**（见 doScanOnce / sweepDirectory），
     * 于是下一轮会再遇到同一个文件。文件本身损坏时永远重试会把整条通道堵在同一个窗口里
     * （后面的新文件全被 SCAN_LIMIT 挡在外面），所以重试用尽后放行水位。
     */
    private const val IMPORT_RETRY_LIMIT = 3

    private const val SETTLE_MS = 2000L
    private const val PRUNE_AFTER_MS = 7L * 24 * 60 * 60 * 1000

    /** 幂等键前缀：`file://` + 绝对路径，与历史目录深扫写入的 `Uri.fromFile(file).toString()` 完全一致 */
    private const val FILE_KEY_PREFIX = "file://"

    /**
     * 可以被 7 天清理的收尾状态。
     *
     * 包含两种失败态：它们要留给用户看/重试，但也没必要永久占表
     * 失败记录也需清理，避免只增不减。
     */
    private val prunableStatuses =
        listOf(TakeoverStatus.IMPORTED, TakeoverStatus.IMPORT_FAILED, TakeoverStatus.DELETE_FAILED)

    /**
     * 一轮扫描的结果。
     *
     * @property handled 本轮真正处理掉（入库 + 删除原文件）的数量。服务用它判断
     *   「这一轮是不是什么都没扫到」—— 空闲时就没必要每 3 分钟唤醒一次存储。
     * @property budgetExhausted 本轮用完了 [SCAN_LIMIT] 预算，还有文件留着没处理。
     *   触发路径：媒体库一次涌入上百行，或某个目录里堆了几千个新文件。服务收到 true
     *   会立刻续跑一轮，而不是等下一次心跳（3 分钟起），否则用户看到的是「存了一堆，半天才动」。
     */
    data class RoundOutcome(
        val handled: Int,
        val budgetExhausted: Boolean,
    )

    /**
     * 一轮扫描的处理名额池（目录深扫用；媒体通道的上限由 [readCandidates] 自己截断）。
     *
     * 名额在**真正要入库之前**扣减，被跳过的文件（已处理过、时间不够、非目标应用）不占名额 ——
     * 否则一个大目录里全是历史文件时，名额会被"看一眼就跳过"的条目白白吃掉。
     */
    private class ScanBudget(
        private val limit: Int,
    ) {
        private var used = 0

        val exhausted: Boolean get() = used >= limit

        /** 扣一个名额；已经用完返回 false，调用方必须停手。 */
        fun tryAcquire(): Boolean {
            if (used >= limit) return false
            used++
            return true
        }
    }

    /**
     * 入库失败记录的本进程重试计数（键 = 幂等键）。
     *
     * 触发路径：IMPORT_FAILED 不推进水位 → 每轮都会重新遇到同一个文件。
     * 计数只放内存：进程重启后重新从 0 开始，正好让「偶发失败」再试一次；
     * 而「永久失败」（文件损坏、磁盘满）在本进程内达到 [IMPORT_RETRY_LIMIT] 后放行水位，
     * 免得把后面的新文件永远挡在窗口外。
     */
    private val importAttempts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * 跑一轮扫描。
     *
     * @param doSweep 是否同时扫「应用自己的保存目录」。
     *   媒体库通道可以高频（相册一有变化就回调），目录深扫只在定时兜底轮做 ——
     *   否则聊天软件、截图这类上万文件的目录会把存储 IO 拖满、整机变卡。
     * @return 本轮结果（见 [RoundOutcome]）。服务用 [RoundOutcome.handled] 判断「什么都没扫到」，
     *   据此把定时兜底的间隔逐步拉长 —— 空闲时没必要每 3 分钟唤醒一次存储。
     */
    suspend fun scanOnce(
        context: Context,
        managedAppDao: ManagedAppDao,
        takeoverJobDao: TakeoverJobDao,
        fileDao: FileDao,
        doSweep: Boolean,
    ): RoundOutcome =
        scanMutex.withLock {
            doScanOnce(context, managedAppDao, takeoverJobDao, fileDao, doSweep)
        }

    /** 真正的一轮扫描；只能由 [scanOnce] 在互斥下调用。 */
    private suspend fun doScanOnce(
        context: Context,
        managedAppDao: ManagedAppDao,
        takeoverJobDao: TakeoverJobDao,
        fileDao: FileDao,
        doSweep: Boolean,
    ): RoundOutcome {
        if (!TakeoverPrefs.isEnabled(context)) return RoundOutcome(handled = 0, budgetExhausted = false)
        val managed = managedAppDao.getAll()
        if (managed.isEmpty()) return RoundOutcome(handled = 0, budgetExhausted = false)
        // 仅在用户开启接管且确实没有任何读取权限时才提示（由 isRestricted 与限流共同约束）。
        if (TakeoverNotifications.isRestricted(context)) {
            // 受限状态写进 TakeoverPrefs 缓存：设置页读的是这个缓存，不在这里写就会一直显示不受限。
            TakeoverPrefs.setRestricted(context, true)
            PjmLogger.w(TAG, "接管受限：无所有文件访问权限且无特权服务")
            TakeoverNotifications.notifyPermissionRestricted(context)
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val packageAddedAtSec = managed.associate { it.packageName to it.addedAt / 1000 }

        // 水位线用 MediaStore 的 _id，而不是 date_added：
        // date_added 是「写入媒体库的时间」，系统/厂商可能延迟索引、甚至写 NULL；
        // 用时间做水位会把这期间保存的文件永久跳过。
        val storedId = prefs.getLong(KEY_LAST_ID, 0L)
        var lastId = storedId
        if (storedId <= 0L) {
            // 首次启用：水位定在当前最大 id，不做历史回填。
            // 读失败时不写水位（包括 0），否则下轮从 0 开始会回扫全相册：
            // 等于把用户整个相册的历史照片回扫一遍（全部搬进库）。读失败保持缺省，下轮重试。
            val maxId = currentMaxMediaId(context)
            if (maxId == null) {
                PjmLogger.w(TAG, "读取 MediaStore 最大 id 失败：本轮不初始化水位（下轮重试），不写 0")
                return if (doSweep) {
                    sweepManagedAppMediaDirs(context, managed, takeoverJobDao, fileDao, prefs)
                } else {
                    RoundOutcome(handled = 0, budgetExhausted = false)
                }
            }
            lastId = maxId
            prefs.edit { putLong(KEY_LAST_ID, lastId) }
            PjmLogger.i(TAG, "接管水位初始化: lastId=" + lastId)
        }

        val found =
            queryNewMedia(context, lastId)
                ?: run {
                    PjmLogger.w(TAG, "MediaStore 查询失败，水位线保持不变")
                    // 受限（无所有文件访问且无特权服务）时第一轮就会查不动：
                    // 通知文案必须明确指向权限问题，而非泛化的「暂时失效」：
                    // 「接管受限」的明确提示（带系统权限页入口，限流 6 小时）。
                    if (TakeoverNotifications.isRestricted(context)) {
                        TakeoverPrefs.setRestricted(context, true)
                        TakeoverNotifications.notifyPermissionRestricted(context)
                    } else {
                        TakeoverNotifications.notifyQueryFailure(context)
                    }
                    // 查询失败也要把目录深扫跑完，并如实回报它处理了几个
                    return if (doSweep) {
                        sweepManagedAppMediaDirs(context, managed, takeoverJobDao, fileDao, prefs)
                    } else {
                        RoundOutcome(handled = 0, budgetExhausted = false)
                    }
                }

        if (found.isNotEmpty()) PjmLogger.i(TAG, "媒体库新增 " + found.size + " 行")
        val candidates = if (found.size > SCAN_LIMIT) found.take(SCAN_LIMIT) else found
        var newWatermark = lastId
        val failedDeletes = mutableListOf<Uri>()
        var handled = 0
        // readCandidates 多读一行才 break，"候选比上限多"本身就说明还有剩余
        var budgetExhausted = found.size > SCAN_LIMIT
        // 媒体通道的处理名额：只有**真的要入库**的候选才扣名额，跳过的（历史文件、非目标应用、
        // 已处理过）不占预算 —— 否则窗口里全是旧文件时，名额会被"看一眼就跳过"的条目吃光。
        val mediaBudget = ScanBudget(SCAN_LIMIT)
        for (item in candidates) {
            if (mediaBudget.exhausted) {
                budgetExhausted = true
                break
            }
            // 协程被取消（onStopJob → Job.cancel）时立刻停手：每处理一个文件就检查一次，
            // 只在挂起点检查取消会白跑一段存储 IO，逐文件检查才能及时停手。
            currentCoroutineContext().ensureActive()
            // 非托管应用的行永远不会由本通道处理：必须推进水位，否则它会一直占住
            // 50 行窗口的队头，让托管应用的新文件永远进不来。
            val addedAtSec =
                packageAddedAtSec[item.owner] ?: run {
                    newWatermark = maxOf(newWatermark, item.id)
                    continue
                }
            // date_added 缺失时退回文件 mtime；两者都拿不到就按「刚插入」处理
            val effectiveSec =
                if (item.dateAdded > 0L) {
                    item.dateAdded
                } else {
                    item.dataPath?.let { File(it).lastModified() / 1000 } ?: (System.currentTimeMillis() / 1000)
                }
            // 应用安装前就存在的历史文件同样不可处理，推进水位避免队头阻塞。
            if (effectiveSec + 2 < addedAtSec) {
                newWatermark = maxOf(newWatermark, item.id)
                continue
            }
            // 幂等键统一成绝对路径（见 canonicalKey / idempotencyKeys），与目录深扫共用同一套键
            val keys = idempotencyKeys(item)
            val key = keys.first()
            val existing = takeoverJobDao.findByAnyUri(keys)
            if (existing != null) {
                when (existing.status) {
                    TakeoverStatus.PENDING -> {
                        // PENDING 写入后进程被杀或 onStopJob 打断会残留：
                        // 超过门限视为崩溃残留，删掉记录让它重走入库：
                        // 原文件既不再入库也不会被删，且这是一条误报的失败。
                        // 注意：shouldSkip 的 true 是「应当跳过」；这里要找的是应回收的残留，
                        // 必须用显式镜像判定，绝不能把活跃 PENDING 当残留删掉后重复导入。
                        if (IngestionSkipPolicy.shouldReclaimPendingOnScan(existing.createdAt)) {
                            takeoverJobDao.deleteByUriAndStatus(existing.uri, TakeoverStatus.PENDING)
                            PjmLogger.i(TAG, "清理崩溃残留的 PENDING 记录，重新入库: " + existing.uri)
                        } else {
                            // 另一条通道/上一轮刚标了 PENDING、还在处理中：水位不动，等它出结果
                            budgetExhausted = true
                            break
                        }
                    }
                    TakeoverStatus.IMPORT_FAILED -> {
                        // IMPORT_FAILED 在重试上限内必须重新尝试，不能当已处理跳过：
                        // 否则水位推进后失败文件就再也扫不到了。
                        // 这里只读计数：递增只发生在入库失败后的 giveUpImport，避免一轮双加把三轮压成两轮。
                        if ((importAttempts[key] ?: 0) >= IMPORT_RETRY_LIMIT) {
                            PjmLogger.w(TAG, "同一文件连续 " + IMPORT_RETRY_LIMIT + " 轮入库失败，放行水位: " + key)
                            newWatermark = maxOf(newWatermark, item.id)
                            continue
                        }
                    }
                    else -> {
                        // IMPORTED / DELETE_FAILED：已经收尾（入库完成；原文件删没删是另一回事），
                        // 水位可以越过这一行 —— 这是水位推进的**唯一**两种允许情形之一。
                        //
                        // **但先确认是同一个文件**：账本主键是路径，而路径不是身份。
                        // 用户删掉原图后用同一个文件名再存一张新图，路径完全相同。
                        // 旧账本行会让这张新图被当成「已处理」而直接跳过 ——
                        // 它永远不会进库，也永远不会被接管，用户以为接管在工作，其实漏了。
                        // 身份（大小 + 修改时间）不符时：作废旧行，当作新文件重新接管。
                        val recorded = TakeoverIdentity.Identity(existing.size, existing.lastModified)
                        val actual =
                            TakeoverIdentity.ofSeconds(
                                size = candidateSize(item),
                                lastModifiedSec = candidateMtimeSec(item),
                            )
                        if (!TakeoverIdentity.sameFile(recorded, actual)) {
                            takeoverJobDao.deleteByUriAndStatus(existing.uri, TakeoverStatus.PENDING)
                            PjmLogger.i(TAG, "接管账本命中同名但不同的文件，作废旧行重新接管: " + item.uri)
                            // 不推进水位：当前文件要重新走一遍接管流程。
                            continue
                        }
                        // 注意：这里不做 DELETE_FAILED 的自愈重试。媒体通道按 _id 水位增量扫描，
                        // 一旦收尾（哪怕删失败）水位就越过了这一行，本分支对同一行**不会**再次进入；
                        // 自愈放在目录深扫里（见 sweepManagedAppMediaDirs），那条通道每轮都会重扫时间窗。
                        importAttempts.remove(key)
                        newWatermark = maxOf(newWatermark, item.id)
                        continue
                    }
                }
            }
            if (!mediaBudget.tryAcquire()) {
                budgetExhausted = true
                break
            }
            takeoverJobDao.register(
                TakeoverJobEntity(
                    uri = key,
                    status = TakeoverStatus.PENDING,
                    size = candidateSize(item),
                    lastModified = candidateMtimeSec(item),
                ),
            )
            val outcome =
                importThenDeleteOriginal(
                    import = { importOne(context, fileDao, item.uri) },
                    delete = { deleteOrTrash(context, item.uri, item.dataPath) },
                )
            if (outcome == ImportDeleteOutcome.IMPORT_FAILED) {
                takeoverJobDao.updateStatusIfFrom(key, TakeoverStatus.PENDING, TakeoverStatus.IMPORT_FAILED)
                PjmLogger.w(TAG, "入库失败，保留原文件: " + item.uri)
                // 第一轮就因权限失败时不能静默：受限场景下每条候选都会走到这里，
                // 由提示侧限流（6 小时一条），用户回到应用时能看到「接管受限」提示条。
                if (TakeoverNotifications.isRestricted(context)) {
                    TakeoverPrefs.setRestricted(context, true)
                    TakeoverNotifications.notifyPermissionRestricted(context)
                }
                // 水位只在 IMPORTED / DELETE_FAILED 时推进：
                // 入库失败时停在失败行之前，下一轮才能重新扫到：
                // 失败文件下一轮再也扫不到（"原文件还在，但再也不会被接管"）。
                // 这里必须直接停掉本轮：水位要停在失败行之前，后面的行留给下一轮，
                // 越过它就等于把这个文件永久跳过。唯一例外是重试用尽（坏文件不能堵死整条通道）。
                if (!giveUpImport(key)) {
                    budgetExhausted = true
                    break
                }
                continue
            }
            importAttempts.remove(key)
            if (outcome == ImportDeleteOutcome.DELETED) {
                takeoverJobDao.updateStatusIfFrom(key, TakeoverStatus.PENDING, TakeoverStatus.IMPORTED)
            } else {
                takeoverJobDao.updateStatusIfFrom(key, TakeoverStatus.PENDING, TakeoverStatus.DELETE_FAILED)
                failedDeletes.add(item.uri)
            }
            // 只有这两种收尾状态才算"真的走完了"，可以推进水位越过这一行
            newWatermark = maxOf(newWatermark, item.id)
            handled++
        }
        // 水位只写「安全位置」：失败文件之前的水位，保证它下一轮还会被扫到
        prefs.edit { putLong(KEY_LAST_ID, newWatermark) }

        if (failedDeletes.isNotEmpty()) TakeoverNotifications.notifyDeleteFailures(context, failedDeletes)
        if (handled > 0) {
            PjmLogger.i(TAG, "接管完成：处理 " + handled + " 个文件，删除失败 " + failedDeletes.size + " 个")
            runCatching {
                takeoverJobDao.pruneFinished(
                    finishedStatuses = prunableStatuses,
                    cutoff = System.currentTimeMillis() - PRUNE_AFTER_MS,
                )
            }
        }

        if (budgetExhausted) {
            // 还有剩余：由服务侧再排一轮（见 TakeoverWatcher / TakeoverJobService 对 RoundOutcome 的处理）
            PjmLogger.i(TAG, "本轮用尽处理预算或遇到待重试的失败文件，剩余留待下一轮")
        }

        if (!doSweep) return RoundOutcome(handled = handled, budgetExhausted = budgetExhausted)
        val sweep = sweepManagedAppMediaDirs(context, managed, takeoverJobDao, fileDao, prefs)
        return RoundOutcome(
            handled = handled + sweep.handled,
            // 目录深扫也可能撞上预算：任一通道还有剩余就要续跑
            budgetExhausted = budgetExhausted || sweep.budgetExhausted,
        )
    }

    /**
     * 当前 MediaStore 表里的最大 _id（首次启用时用于定位水位，不做历史回填）。
     *
     * 读失败返回 null —— 调用方据此放弃本轮水位初始化，绝不把 0 当水位落盘。
     */
    private fun currentMaxMediaId(context: Context): Long? {
        val collection = mediaFilesCollection()
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val sortOrder = MediaStore.MediaColumns._ID + " DESC"
        return try {
            val cursor = context.contentResolver.query(collection, projection, null, null, sortOrder)
            if (cursor == null) {
                PjmLogger.w(TAG, "读取 MediaStore 最大 id 返回空游标")
                null
            } else {
                cursor.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
            }
        } catch (e: Exception) {
            PjmLogger.w(TAG, "读取 MediaStore 最大 id 失败: " + e.message)
            null
        }
    }

    /**
     * 媒体库文件集合。
     *
     * `MediaStore.VOLUME_EXTERNAL` 是 API 29 才引入的卷名常量，minSdk 24 上必须退回
     * 旧的 `"external"` 字面量，避免旧系统上取到无效集合。
     */
    private fun mediaFilesCollection(): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Files.getContentUri("external")
        }

    /**
     * 目录深扫：按应用找它自己的保存目录，逐个扫一遍。
     *
     * 与媒体通道共用同一个每轮预算 [SCAN_LIMIT]（[ScanBudget] 在两条通道间各建一份，
     * 也就是一轮最多 50 + 50 个文件）。触发路径：聊天软件/截图目录动辄上万文件，
     * 无上限时一轮能跑几分钟，超过 10 分钟任务时限后取消协程：
     * 而 walkTopDown 的 forEach 里没有取消检查，取消只能等到下一个挂起点。
     */
    private suspend fun sweepManagedAppMediaDirs(
        context: Context,
        managed: List<ManagedAppEntity>,
        takeoverJobDao: TakeoverJobDao,
        fileDao: FileDao,
        prefs: android.content.SharedPreferences,
    ): RoundOutcome {
        val storageRoot = Environment.getExternalStorageDirectory() ?: return RoundOutcome(0, false)
        val now = System.currentTimeMillis()
        // 全局水位只用来「跳过没变化的目录」；真正的「哪些文件算新」要按每个应用各自的加入时间算，
        // 不能取所有应用的最大值 —— 新加进来的应用会把老应用的时间线一起抬高，漏掉老应用的保存。
        val cutoff = lastSweepMs(prefs)
        val budget = ScanBudget(SCAN_LIMIT)
        var handled = 0
        val failedDeletes = mutableListOf<Uri>()
        val sharedRoots = listOf("Pictures", "DCIM", "Movies", "Download")
        val rootChildren =
            sharedRoots.associateWith { root ->
                File(storageRoot, root)
                    .takeIf { it.isDirectory }
                    ?.listFiles()
                    ?.filter { it.isDirectory }
                    .orEmpty()
            }
        var processedAllDirs = true
        var budgetExhausted = false
        for (app in managed) {
            if (budget.exhausted) {
                processedAllDirs = false
                break
            }
            val perAppCutoff = maxOf(cutoff, app.addedAt)
            for (dir in appSaveDirectories(storageRoot, app, rootChildren)) {
                if (!dir.isDirectory) continue
                if (!dirHasRecentChanges(dir, perAppCutoff)) continue
                // 只在目录真的有变化时记一条：出问题时能直接看出这轮到底检查了哪些目录
                PjmLogger.i(TAG, "目录有变化: " + dir.absolutePath)
                val swept =
                    sweepDirectory(context, dir, perAppCutoff, now, budget, takeoverJobDao, fileDao, failedDeletes)
                handled += swept.handled
                budgetExhausted = budgetExhausted || swept.budgetExhausted
                if (swept.fullyScanned) {
                    // 只有整棵目录扫完了才把它算进"已扫到此刻"：目录里还有没处理完的文件时
                    // 推进全局水位，这些文件会因为 lastModified < 新水位而被下一轮跳过（永久漏扫）。
                    continue
                }
                processedAllDirs = false
                if (budget.exhausted) break
            }
        }
        // 预算用完时**不**推进全局目录水位：剩下的文件要在下一轮按同一个时间窗重新被捡到
        if (processedAllDirs) {
            prefs.edit { putLong(KEY_LAST_SWEEP, now) }
        } else {
            PjmLogger.i(TAG, "目录深扫未扫完（预算用尽或跳过失败文件），全局水位保持不变，下一轮继续")
        }
        if (failedDeletes.isNotEmpty()) TakeoverNotifications.notifyDeleteFailures(context, failedDeletes)
        if (handled > 0) PjmLogger.i(TAG, "目录接管完成：处理 " + handled + " 个文件，删除失败 " + failedDeletes.size + " 个")
        return RoundOutcome(handled = handled, budgetExhausted = budgetExhausted)
    }

    private fun lastSweepMs(prefs: android.content.SharedPreferences): Long = prefs.getLong(KEY_LAST_SWEEP, 0L)

    private fun appSaveDirectories(
        storageRoot: File,
        app: ManagedAppEntity,
        rootChildren: Map<String, List<File>>,
    ): List<File> {
        val result = mutableListOf(File(storageRoot, "Android/media/" + app.packageName))
        val genericTokens = setOf("com", "org", "net", "android", "app", "apps", "web", "mobile", "client")
        val label = app.displayName.trim()
        val labels =
            buildList {
                if (label.isNotEmpty()) add(label)
                app.packageName
                    .split('.')
                    .filter { it.length >= 4 && it.lowercase() !in genericTokens }
                    .forEach { add(it) }
            }.distinctBy { it.lowercase() }
        if (labels.isEmpty()) return result
        for ((_, children) in rootChildren) {
            if (children.isEmpty()) continue
            children.forEach { child ->
                val matched =
                    labels.any { label ->
                        child.name.equals(label, ignoreCase = true) ||
                            child.name.startsWith(label + "-", ignoreCase = true) ||
                            child.name.startsWith(label + " ", ignoreCase = true)
                    }
                if (matched) result.add(child)
            }
        }
        // 目录名猜不到时的兜底：**按包名**再找一遍应用专属目录。
        // `Pictures/WeChat` 这类目录，若应用 label 是「微信」且包名分段不含 WeChat，
        // 上面的 label 匹配就落空；而媒体通道又要求 OWNER_PACKAGE_NAME 非空，
        // 部分 ROM 该列返回 null —— 两头都扫不到，文件被静默漏接管（#89）。
        // 应用专属目录（Android/media、DCIM 等）下的同名子目录按包名找即可。
        for ((_, children) in rootChildren) {
            if (children.isEmpty()) continue
            children.forEach { child ->
                val name = child.name
                if (name.equals(app.packageName, ignoreCase = true) ||
                    name.startsWith(app.packageName + ".", ignoreCase = true)
                ) {
                    result.add(child)
                }
            }
        }
        return result.distinctBy { it.absolutePath }
    }

    private fun dirHasRecentChanges(
        dir: File,
        cutoff: Long,
        depth: Int = 0,
    ): Boolean {
        if (dir.lastModified() > cutoff) return true
        if (depth >= 2) return false
        val children = dir.listFiles() ?: return false
        return children.any { it.isDirectory && dirHasRecentChanges(it, cutoff, depth + 1) }
    }

    /**
     * 扫一个目录（递归），受 [budget] 约束。
     *
     * @return [DirSweep]：处理了几个、是否真的扫到底。
     *   只要预算用尽或协程被取消，`fullyScanned` 就是 false ——
     *   调用方据此**不**推进全局目录水位，剩余文件下一轮按同一个时间窗重新捡起。
     */
    private suspend fun sweepDirectory(
        context: Context,
        dir: File,
        cutoff: Long,
        now: Long,
        budget: ScanBudget,
        takeoverJobDao: TakeoverJobDao,
        fileDao: FileDao,
        failedDeletes: MutableList<Uri>,
    ): DirSweep {
        var handled = 0
        // 达到重试上限被放弃的文件：本轮跳过它，但目录不能算「扫完」，
        // 否则全局水位越过它，文件再也不会被捡起（明明还在磁盘上）。
        var skippedFailedImport = false
        for (file in dir.walkTopDown()) {
            // 预算用尽立刻停手，剩余文件留给下一轮：
            // 会把这一轮拖到系统给的 10 分钟时限之外。
            if (budget.exhausted) return DirSweep(handled = handled, budgetExhausted = true, fullyScanned = false)
            // 协程被取消（TakeoverJobService.onStopJob → Job.cancel）时在这里真正中断：
            // walkTopDown 本身不检查取消，只在挂起点（DB / IO 调用）才会抛出。
            currentCoroutineContext().ensureActive()
            if (!matchesSweepFilter(file, cutoff, now)) continue
            val uri = Uri.fromFile(file)
            // 幂等键与媒体库通道共用（见 [canonicalKey]）：同一文件两条通道只留一行记录
            val key = canonicalKey(uri, file.absolutePath)
            val existing = takeoverJobDao.findByUri(key)
            if (existing != null) {
                // 已入库但当年删不掉的行：每轮重扫时补删一次。用户后来装了 Shizuku、
                // 或系统后来允许删除，这里就能自动收尾，不必等他去点通知一条条手工清。
                //
                // **删之前必须确认身份**：账本主键是路径，而路径不是身份。
                // 用户删掉原图后用同一个文件名再存一张新图，两者的路径完全相同。
                // 旧账本行会把新图当成「当初那个删不掉的文件」——这里一删，
                // 新图就被销毁了，而且它从未进过库，用户永远找不回来。
                // 判定用登记时记录的大小 + 修改时间（见 TakeoverIdentity）。
                if (existing.status == TakeoverStatus.DELETE_FAILED) {
                    val recorded = TakeoverIdentity.Identity(existing.size, existing.lastModified)
                    val actual = TakeoverIdentity.of(file.length(), file.lastModified())
                    if (!TakeoverIdentity.sameFile(recorded, actual)) {
                        // 不是同一个文件：旧账本行描述的是另一个（已经不存在的）文件。
                        // 删掉旧行，让当前这个文件按新文件重新走一遍接管流程。
                        takeoverJobDao.deleteByUriAndStatus(key, TakeoverStatus.DELETE_FAILED)
                        PjmLogger.i(TAG, "接管账本命中同名但不同的文件，作废旧行重新接管: " + file.absolutePath)
                        continue
                    }
                    // **身份未知时不删**：sameFile 在身份未知时恒返回 true
                    // （TakeoverIdentity.kt:73），此时「同名的新文件」与「当初那个」
                    // 无法区分。删除是不可逆操作，宁可让原件留在相册里让用户自己处理，
                    // 也不能赌一把同名文件是不是当初那个 —— 赌错就是销毁用户的新数据。
                    if (!TakeoverIdentity.isKnown(existing.size, existing.lastModified)) {
                        takeoverJobDao.deleteByUriAndStatus(key, TakeoverStatus.DELETE_FAILED)
                        PjmLogger.w(
                            TAG,
                            "接管账本缺少文件身份，无法确认同名文件是否同一个，放弃自动补删（原件保留）: " +
                                file.absolutePath,
                        )
                        continue
                    }
                    if (file.delete() || deleteViaPrivilegedChannel(context, file.absolutePath)) {
                        takeoverJobDao.updateStatusIfFrom(key, TakeoverStatus.DELETE_FAILED, TakeoverStatus.IMPORTED)
                        PjmLogger.i(TAG, "补删历史失败原件成功: " + file.absolutePath)
                    }
                    continue
                }
                if (existing.status != TakeoverStatus.IMPORT_FAILED) continue
                // 只读计数：递增只发生在本次真的入库失败时（见下方 giveUpImport）。
                // 已达上限就放弃这次重试，但必须让 fullyScanned=false 保住目录水位。
                if ((importAttempts[key] ?: 0) >= IMPORT_RETRY_LIMIT) {
                    skippedFailedImport = true
                    continue
                }
            }
            if (!budget.tryAcquire()) return DirSweep(handled = handled, budgetExhausted = true, fullyScanned = false)
            takeoverJobDao.register(
                TakeoverJobEntity(
                    uri = key,
                    status = TakeoverStatus.PENDING,
                    size = file.length(),
                    lastModified = file.lastModified() / 1000L,
                ),
            )
            val outcome =
                importThenDeleteOriginal(
                    import = { importOne(context, fileDao, uri) },
                    delete = { file.delete() || deleteViaPrivilegedChannel(context, file.absolutePath) },
                )
            if (outcome == ImportDeleteOutcome.IMPORT_FAILED) {
                takeoverJobDao.updateStatusIfFrom(key, TakeoverStatus.PENDING, TakeoverStatus.IMPORT_FAILED)
                // 只有真正失败这一次才递增；与媒体通道同一计数，一轮不再双加。
                giveUpImport(key)
                PjmLogger.w(TAG, "目录接管入库失败，保留原文件: " + file.absolutePath)
                // 目录通道同理：受限时目录里的文件也读不出来（无全盘访问会被系统拒绝），
                // 不再只是落一行日志后静默重试。
                if (TakeoverNotifications.isRestricted(context)) {
                    TakeoverPrefs.setRestricted(context, true)
                    TakeoverNotifications.notifyPermissionRestricted(context)
                }
                // 与媒体通道同一条规则：入库失败的文件不能被"处理过"的水位越过。
                // 这里只跳过它自己，目录的全局水位由调用方保持不动（fullyScanned=false），
                // 下一轮按同一时间窗重新扫到这个目录，它会被再次尝试。
                // 入库失败是「没有更多可立即处理的活」：保住水位但不触发 1.5 秒续跑，
                // 否则永久失败的文件会让每一轮扫描都空转整棵树。
                return DirSweep(handled = handled, budgetExhausted = false, fullyScanned = false)
            }
            importAttempts.remove(key)
            if (outcome == ImportDeleteOutcome.DELETED) {
                takeoverJobDao.updateStatusIfFrom(key, TakeoverStatus.PENDING, TakeoverStatus.IMPORTED)
                handled++
            } else {
                takeoverJobDao.updateStatusIfFrom(key, TakeoverStatus.PENDING, TakeoverStatus.DELETE_FAILED)
                failedDeletes.add(uri)
                handled++
            }
        }
        // 到达重试上限被跳过：保住水位，但 budgetExhausted=false，不进入无限续跑环路。
        return DirSweep(handled = handled, budgetExhausted = budget.exhausted, fullyScanned = !skippedFailedImport)
    }

    /** 目录深扫的单文件筛选：只看"这段时间里新落盘、且已经写完（有沉降期）"的真实文件 */
    private fun matchesSweepFilter(
        file: File,
        cutoff: Long,
        now: Long,
    ): Boolean =
        file.isFile &&
            file.length() > 0 &&
            file.lastModified() > cutoff &&
            file.lastModified() < now - SETTLE_MS &&
            !file.name.startsWith(".") &&
            !file.name.endsWith(".tmp") &&
            !file.name.endsWith(".pending")

    /**
     * 记一次入库失败，返回"是否应该放弃重试"。
     *
     * 触发路径：IMPORT_FAILED 不推进水位 → 同一个文件每轮都会被重新捡起。
     * 偶发失败（权限抖动、临时文件被占用）重试几次就好；永久失败（文件损坏、磁盘满）
     * 必须放行水位，否则它会把窗口后面的新文件全挡住。计数在进程重启后归零，正好再试一次。
     */
    private fun giveUpImport(key: String): Boolean {
        val times = importAttempts.merge(key, 1, Int::plus) ?: 1
        return times >= IMPORT_RETRY_LIMIT
    }

    /** 单目录深扫的结果：处理数量 + 是否真的扫到底（false 表示还有剩余留给下一轮） */
    private data class DirSweep(
        val handled: Int,
        /** 本轮预算真的用尽（还有文件可处理），需要立即续跑。 */
        val budgetExhausted: Boolean,
        /** 是否扫完整棵树；false 时全局水位保持不变，失败文件不会因水位越过而永久漏掉。 */
        val fullyScanned: Boolean,
    )

    /**
     * 幂等键：同一个文件可能来自两条通道 —— 媒体库给 `content://media/...`，
     * 目录深扫给 `file:///storage/...`。两条通道必须用同一键，否则删除失败时同一文件
     * 会被另一条通道当成新文件再入库一份（两个 UUID 副本）。
     *
     * 统一成「绝对路径」：能拿到真实路径就用路径键（与历史目录深扫写入的键完全一致），
     * 拿不到（媒体行没有 DATA）才退回 content uri。
     */
    private fun canonicalKey(
        uri: Uri,
        dataPath: String?,
    ): String {
        val path = dataPath ?: if (uri.scheme == "file") uri.path else null
        return if (!path.isNullOrBlank()) FILE_KEY_PREFIX + File(path).absolutePath else uri.toString()
    }

    /**
     * 媒体库候选行的查询键：路径键优先，同时带上 content uri 键 ——
     * 历史记录可能只存了 content uri，两个都查才不会重复入库。
     */
    private fun idempotencyKeys(item: MediaCandidate): List<String> {
        val canonical = canonicalKey(item.uri, item.dataPath)
        val raw = item.uri.toString()
        return if (canonical == raw) listOf(canonical) else listOf(canonical, raw)
    }

    private data class MediaCandidate(
        val id: Long,
        val uri: Uri,
        val owner: String,
        val dateAdded: Long,
        val dataPath: String?,
    )

    /**
     * 候选文件的大小（字节）。取不到时返回 0（身份未知）。
     *
     * 媒体库通道拿的是 content:// URI，取大小要走一次 ContentResolver 查询；
     * 拿不到真实路径时（绝大多数情况下 DATA 都有值）就退化为 0 ——
     * 身份未知时账本不做基于身份判断的破坏性删除。
     */
    private fun candidateSize(item: MediaCandidate): Long =
        item.dataPath?.let { path ->
            runCatching { File(path).length() }.getOrDefault(0L)
        } ?: 0L

    /**
     * 候选文件的修改时间（**秒**）。
     *
     * 统一到秒：媒体库记录的 DATE_MODIFIED 是秒，目录深扫的 File.lastModified() 是毫秒，
     * 不统一的话同一文件在两条通道会算出两个身份，白白当成两个文件各导入一份。
     */
    private fun candidateMtimeSec(item: MediaCandidate): Long =
        item.dataPath?.let { path ->
            runCatching { File(path).lastModified() / 1000L }.getOrDefault(0L)
        } ?: 0L

    private fun queryNewMedia(
        context: Context,
        lastId: Long,
    ): List<MediaCandidate>? {
        // API 28 及以下没有 OWNER_PACKAGE_NAME：媒体库通道无法把文件归属到具体应用。
        // 这类系统上整体跳过媒体库通道（目录深扫仍按应用目录/label 捡文件）——
        // 若改成「跳过 owner 过滤」，用户自己拍的照片也会被搬进库，比漏扫更糟。
        // 返回空列表而不是 null：避免每轮都发一条「接管失效」通知。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            PjmLogger.d(TAG, "系统低于 Android 10（无 OWNER_PACKAGE_NAME），跳过媒体库通道，仅目录深扫")
            return emptyList()
        }
        val collection = mediaFilesCollection()
        val projection =
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.DATA,
            )
        val selection = MediaStore.MediaColumns._ID + " > ?"
        val selectionArgs = arrayOf(lastId.toString())
        val sortOrder = MediaStore.MediaColumns._ID + " ASC"
        // 这里**只能**用普通查询。Bundle 的 QUERY_ARG_*（LIMIT）在部分机型上会静默返回
        // 空游标：不抛异常、也走不到回退分支，结果就是"相册里有 4 张新图，媒体库通道一次都没看到"，
        // 只能等 3 分钟一次的目录深扫兜底 —— 用户看到的就是"只有打开 App 才动"。
        // 普通查询本身不需要 LIMIT：readCandidates 收满 SCAN_LIMIT 就 break。
        return try {
            readCandidates(
                context = context,
                collection = collection,
                projection = projection,
                selection = selection,
                selectionArgs = selectionArgs,
                sortOrder = sortOrder,
            )
        } catch (e: Exception) {
            PjmLogger.w(TAG, "查询 MediaStore 失败: " + e.message)
            null
        }
    }

    private fun readCandidates(
        context: Context,
        collection: Uri,
        projection: Array<String>,
        selection: String? = null,
        selectionArgs: Array<String>? = null,
        sortOrder: String? = null,
    ): List<MediaCandidate> {
        val result = mutableListOf<MediaCandidate>()
        // 只用普通查询：Bundle 的 QUERY_ARG_* 重载是 API 26+，本文件 minSdk 24 ——
        // 低版本机型上连方法都找不到，高版本机型上又会静默返回空游标（见上面注释）。
        val cursor = context.contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)
        cursor?.use { c ->
            val idColumn = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val ownerColumn = c.getColumnIndexOrThrow(MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
            val dateColumn = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val dataColumn = c.getColumnIndex(MediaStore.MediaColumns.DATA)
            while (c.moveToNext()) {
                val owner = c.getString(ownerColumn) ?: continue
                result.add(
                    MediaCandidate(
                        id = c.getLong(idColumn),
                        uri = ContentUris.withAppendedId(collection, c.getLong(idColumn)),
                        owner = owner,
                        dateAdded = if (c.isNull(dateColumn)) 0L else c.getLong(dateColumn),
                        dataPath = if (dataColumn >= 0 && !c.isNull(dataColumn)) c.getString(dataColumn) else null,
                    ),
                )
                if (result.size > SCAN_LIMIT) break
            }
        }
        return result
    }

    private suspend fun importOne(
        context: Context,
        fileDao: FileDao,
        uri: Uri,
    ): Boolean =
        try {
            val summary =
                IngestionEngine.store(
                    context = context,
                    uris = listOf(uri),
                    fileDao = fileDao,
                    taskId = TakeoverImportTaskId.ID,
                )
            // 跳过也算成功：否则重复 URI 会被重试耗尽后推进水位（#88）
            val ok = summary.imported > 0 || summary.skipped > 0
            if (summary.imported > 0) TakeoverPrefs.setRestricted(context, false)
            ok
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 取消不是入库失败：吞掉会让调用方继续走失败分支甚至删原件
            throw e
        } catch (e: Throwable) {
            PjmLogger.e(TAG, "接管入库异常: " + uri, e)
            false
        } finally {
            kotlinx.coroutines.withContext<Unit>(kotlinx.coroutines.NonCancellable) { CabinetManager.clearProgress(TakeoverImportTaskId.ID) }
        }

    /** 入库完成之后、删除原件之前的唯一收尾顺序。 */
    internal enum class ImportDeleteOutcome {
        IMPORT_FAILED,
        DELETED,
        DELETE_FAILED,
    }

    /**
     * 先入库，再在删除原件之前检查取消。
     *
     * 两条接管通道（媒体库与目录深扫）都必须走这里，否则取消正好落在
     * 「入库成功」与「删原件」之间时，IngestionEngine 的取消回滚会删掉库内副本，
     * 而原件又被照常删除 —— 用户同时失去原件与副本。
     */
    internal suspend fun importThenDeleteOriginal(
        import: suspend () -> Boolean,
        delete: suspend () -> Boolean,
    ): ImportDeleteOutcome {
        if (!import()) return ImportDeleteOutcome.IMPORT_FAILED
        currentCoroutineContext().ensureActive()
        return if (delete()) ImportDeleteOutcome.DELETED else ImportDeleteOutcome.DELETE_FAILED
    }

    /**
     * 删除已入库的原文件（三级回退）。
     *
     * 前三步走媒体库授权模型，最后一步走特权通道按真实路径删：Android 11+ 上
     * 没有「所有文件访问」时，前两步必然抛 SecurityException（需要用户逐次确认），
     * 光靠它们会让每一张被接管的图都停在 DELETE_FAILED。特权通道（内置 shell / Shizuku）
     * 不受该模型约束，删掉底层文件后媒体库会自行清理对应行。
     *
     * @param dataPath 媒体行里的真实路径；为 null 时无特权回退可用
     */
    private suspend fun deleteOrTrash(
        context: Context,
        uri: Uri,
        dataPath: String? = null,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val outcome =
                TakeoverDeletePolicy.attempt(
                    direct = { context.contentResolver.delete(uri, null, null) },
                    trash = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }
                            context.contentResolver.update(uri, values, null, null)
                        } else {
                            0
                        }
                    },
                    privileged = { deleteViaPrivilegedChannel(context, dataPath) },
                )
            if (!outcome.succeeded) {
                PjmLogger.w(TAG, "原文件三级删除全部失败: " + uri)
            } else if (outcome != TakeoverDeletePolicy.Outcome.DIRECT) {
                // 非直接删除要留痕：用户下次看到「已接管」但文件在回收站/被 shell 删掉时能对上号
                PjmLogger.i(TAG, "原文件通过 " + outcome + " 删除: " + uri)
            }
            outcome.succeeded
        }

    /**
     * 特权通道删除：按真实路径让 shell 身份删文件。
     *
     * 没有特权通道、或媒体行没给出真实路径时返回 false（调用方继续按失败处理）。
     */
    private suspend fun deleteViaPrivilegedChannel(
        context: Context,
        dataPath: String?,
    ): Boolean {
        if (dataPath.isNullOrBlank()) return false
        if (!ShizukuBridge.isAvailable()) return false
        return ShizukuBridge.deletePath(context, dataPath)
    }
}
