package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.data.db.FileDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 后台补齐缩略图。
 *
 * 1. 启动后自动生成缺失的视频缩略图并落盘，已有缓存不重复生成。
 * 2. 仅在 [CabinetManager.isOperationActive] 为 false 时运行，让位于导入、删除、扫描等用户操作，
 *    被抢占时等下一轮。
 * 3. 每轮对齐：库内缺缩略图的生成，磁盘上源文件已删或不在库中的孤儿缩略图清理。
 * 4. 库变化（[CabinetManager.refreshSignal]）后带防抖重新调度。
 */
@Singleton
class ThumbnailSyncManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
    ) {
        /** 上次清扫孤儿指纹的时间；构建全量图片集合代价高，需要限频 */
        @Volatile
        private var lastFingerprintSweepAt = 0L

        /**
         * 每个视频的解码失败次数。
         * 解码不出缩略图的视频（0 字节、编码不支持、分片流）永远生成不出来，
         * 不记次数就会每轮都白解一遍、反复耗电。
         */
        private val failedAttempts = java.util.concurrent.ConcurrentHashMap<String, Int>()

        private companion object {
            const val FINGERPRINT_SWEEP_INTERVAL_MS = 30L * 60 * 1000

            /** 同一视频连续解码失败多少次后，本进程内不再重试 */
            const val MAX_DECODE_ATTEMPTS = 3

            /** 每轮最多从缩略图补齐多少张图的感知数据，避免一次占满解码线程 */
            const val FINGERPRINT_BATCH = 120
        }

        /** 解码并发限制（避免与浏览列表解码抢 IO） */
        private val decodeSemaphore = Semaphore(3)

        /** 每批生成数量；分批执行以便及时让位，避免长时间独占 IO */
        private val BATCH_SIZE = 40

        init {
            // 库变化后重新调度；refreshSignal 高频触发时由防抖合并
            AppBackgroundScope.scope.launch {
                CabinetManager.refreshSignal.collect {
                    scheduleSync(initialDelayMs = 2500)
                }
            }
        }

        /**
         * 调度一轮缩略图对齐；已有任务进行中时忽略本次调用。
         *
         * @param initialDelayMs 启动延迟，冷启动时让位首屏加载
         */
        @Volatile
        private var syncJob: Job? = null

        /** 正在进行的调度锁：scheduleSync 会被主线程与 IO 线程同时调用 */
        private val scheduleLock = Any()

        fun scheduleSync(initialDelayMs: Long = 2000) {
            // 「检查后赋值」不加锁时，主线程（MainApplication.onCreate）与 IO 线程
            // （refreshSignal 收集协程）可能同时通过判断、各自 launch，
            // 后写者覆盖前者的 Job 引用 —— 先启动的那个协程从此无人引用、无法取消，
            // 会一直循环 syncOnce() 反复解码视频帧（耗电、抢 IO）。
            synchronized(scheduleLock) {
                if (syncJob?.isActive == true) return
                syncJob = AppBackgroundScope.scope.launch { runSyncLoop(initialDelayMs) }
            }
        }

        /** 一轮一轮对齐缩略图，直到没有可处理的缺口或被取消 */
        private suspend fun runSyncLoop(initialDelayMs: Long) {
            delay(initialDelayMs)
            // 有其他任务进行中时等待让位，不抢占进度提示
            while (currentCoroutineContext().isActive && CabinetManager.isOperationActive) delay(10_000)
            while (currentCoroutineContext().isActive) {
                if (CabinetManager.isOperationActive) {
                    delay(10_000)
                    continue
                }
                if (!syncOnce()) break
                // 解码失败（0 字节 / 编码不支持 / 分片流）的视频永远生成不出缩略图，
                // missing 集合不会收敛，1.5 秒一轮无退避地反复
                // setDataSource + getFrameAtTime 会持续耗电发热。
                // 连续空转时指数退避，给系统与用户一个喘息窗口。
                idleRounds++
                delay(backoffMs(idleRounds))
            }
        }

        /** 连续「还有缺失但没生成出一个」的轮次，用于退避 */
        @Volatile
        private var idleRounds = 0

        private fun backoffMs(rounds: Int): Long = ThumbnailSyncPolicy.backoffMs(rounds)

        /**
         * 执行一轮对齐：先清理孤儿缩略图，再生成缺失缩略图。
         *
         * @return true 表示仍有未生成项，需要下一轮继续；false 表示已对齐
         */
        private suspend fun syncOnce(): Boolean {
            if (CabinetManager.isOperationActive) return false

            // 图片与视频都要持久缩略图：图片以前由 Coil 直接解码原图且禁用磁盘缓存，
            // 巨图每次冷启动/内存淘汰后都要重新解码。SVG 等矢量格式排除，交给 Coil。
            val images =
                try {
                    fileDao.getFilesByCategoryOnce(CabinetManager.CAT_IMAGES).filter { ThumbnailCache.canGenerateThumbnail(it) }
                } catch (_: Exception) {
                    emptyList()
                }
            val videos =
                try {
                    fileDao.getFilesByCategoryOnce(CabinetManager.CAT_VIDEOS) +
                        fileDao.getFilesByCategoryOnce(CabinetManager.CAT_BILI_VIDEOS)
                } catch (_: Exception) {
                    emptyList()
                }
            val targets = images + videos

            // 1) 列一次目录，同时得到「哪些缩略图存在」与「哪些是孤儿」。
            //
            // 孤儿清理与「判缺失」本来都在目录清单里，没必要分开算：
            // 判缺失曾经走逐条 hasThumbnail（每条一次 stat），视频上千条时
            // 就是上千次多余的系统调用，而这个后台任务的目标恰恰是降低 IO。
            val thumbNames = targets.mapTo(HashSet(targets.size * 2)) { ThumbnailCache.thumbName(it) }
            val existingNames = HashSet<String>(targets.size * 2)
            // 目录列举失败时退回逐条判：漏判会让已有的缩略图被当成缺失重新生成一遍
            // （解码成本远高于一次 stat），所以宁可多 stat 也不能误判。
            var listed = false
            try {
                val files = ThumbnailCache.thumbDir(context).listFiles()
                if (files != null) {
                    listed = true
                    files.forEach { f ->
                        val name = f.name
                        // 跳过正在写入的临时文件（<name>.<uuid>.tmp）：并发生成时删除它会让本次写入失败
                        if (name.endsWith(".tmp")) return@forEach
                        if (name in thumbNames) {
                            if (f.length() > 0) existingNames.add(name)
                        } else {
                            try {
                                f.delete()
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }

            // 1b) 清理孤儿感知指纹：需遍历全部图片构建路径集合，半小时最多执行一次
            val now = System.currentTimeMillis()
            if (now - lastFingerprintSweepAt > FINGERPRINT_SWEEP_INTERVAL_MS) {
                lastFingerprintSweepAt = now
                try {
                    val images = fileDao.getFilesByCategoryOnce(CabinetManager.CAT_IMAGES)
                    // 图片集合为空时也必须执行清扫：否则分类被清空或整体改类后，指纹目录再不会被扫到，
                    // .g32/.g64 会永久泄漏（数万张图可达上百 MB）。空集合意味着白名单为空，应清空目录。
                    val validNames = HashSet<String>(images.size * 2)
                    images.forEach { validNames.addAll(ImageFingerprintCache.fingerprintFileNames(it)) }
                    ImageFingerprintCache.fingerprintDir(context).listFiles()?.forEach { f ->
                        // 原子写的临时文件不在白名单中，但属于在写文件，不能当孤儿删除
                        if (f.name.endsWith(".tmp")) return@forEach
                        if (f.name !in validNames) {
                            try {
                                f.delete()
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }

            // 2) 只处理缺缩略图的视频，数量在几十到一千量级。
            // 判据来自上面那次目录清单，不再逐条 stat；列举失败时退回逐条判。
            val missing =
                if (listed) {
                    targets.filter { ThumbnailCache.thumbName(it) !in existingNames }
                } else {
                    targets.filter { !ThumbnailCache.hasThumbnail(context, it) }
                }
            if (missing.isEmpty()) {
                // 全部对齐：顺手清掉不再相关的失败计数，避免进程内无界增长
                failedAttempts.keys.retainAll(targets.mapTo(HashSet()) { it.relativePath })
                // 缩略图都齐了，但旧库可能还缺感知数据：从已落盘的小图回填；还有剩余就继续下一轮
                return backfillMissingFingerprints(images)
            }

            // 3) 分批生成；期间用户操作抢占时让位，下一轮继续。
            // 批次选取整体交给 ThumbnailSyncPolicy.selectBatch：它先剔除已达失败上限的视频、
            // 再取前 N 个。顺序不能反 —— 反了就等于「坏文件继续占满每一个批次」。
            val missingPaths = missing.map { it.relativePath }
            val batchPaths = ThumbnailSyncPolicy.selectBatch(missingPaths, failedAttempts, BATCH_SIZE)
            if (batchPaths.isEmpty()) {
                // 剩下全是解不出来的坏文件：缩略图到此为止，只继续回填仍缺的感知数据。
                return backfillMissingFingerprints(images)
            }
            val batchByPath = missing.associateBy { it.relativePath }
            val batch = batchPaths.mapNotNull { batchByPath[it] }
            // 并发自增必须用原子类型：下面每个 async 都在不同线程上跑，
            // 普通 Int 的 `++` 会丢计数（读-改-写不是原子的），
            // 而「本轮有没有产出」决定要不要重置退避。
            val generated = AtomicInteger(0)
            // 必须真的并发，否则 decodeSemaphore(3) 形同虚设（#82）：
            // batch.forEach { ... decodeSemaphore.withPermit { ... } } 是不行的，
            // forEach 本身串行 —— 同一时刻只有 1 个解码在跑，信号量的许可数毫无意义。
            // 因此 async 并发发起、由信号量限流。
            coroutineScope {
                batch
                    .map { entity ->
                        async {
                            if (CabinetManager.isOperationActive) return@async
                            decodeSemaphore.withPermit {
                                withContext(Dispatchers.IO) {
                                    try {
                                        val generatedThumb =
                                            if (FileUtils.isVideoFile(entity.name)) {
                                                ThumbnailCache.generateVideoThumbnail(context, entity)
                                            } else {
                                                ImageThumbnailGenerator.generate(context, entity)
                                            }
                                        if (generatedThumb != null) {
                                            generated.incrementAndGet()
                                            // 这个视频能出缩略图，把它从失败计数里清掉
                                            failedAttempts.remove(entity.relativePath)
                                        } else {
                                            // 解码失败（0 字节、编码不支持、分片流）的视频永远生成不出缩略图；
                                            // 记次数，超过阈值后本轮跳过，避免每轮都白解一遍。
                                            val attempts = (failedAttempts[entity.relativePath] ?: 0) + 1
                                            failedAttempts[entity.relativePath] = attempts
                                        }
                                    } catch (_: Exception) {
                                        val attempts = (failedAttempts[entity.relativePath] ?: 0) + 1
                                        failedAttempts[entity.relativePath] = attempts
                                    }
                                }
                            }
                        }
                    }.awaitAll()
            }
            // 本轮真的产出了缩略图 → 重置退避；一个都没产出说明卡在坏文件上
            if (generated.get() > 0) idleRounds = 0
            // 缩略图同步也负责补齐缺失的图片感知数据（dHash / 灰度 / 验证签名）：
            // 新图在上面生成缩略图时已从同一次解码顺手派生；这里兜住旧库与历史上跳过的图，
            // 从已落盘的小 JPEG 解码派生，不必重开原图。
            val fingerprintsPending = backfillMissingFingerprints(images)
            // 从已经算好的 missing 派生，不要对全库视频再逐条 stat 一遍
            // （那是 O(N) 次磁盘 IO，恰好与本同步任务「降低后台 IO」的目标相反）。
            return ThumbnailSyncPolicy.hasRemaining(missingPaths, failedAttempts) || fingerprintsPending
        }

        /**
         * 补齐既有缩略图但感知数据不完整的图片（每轮最多 [FINGERPRINT_BATCH] 张，失败不阻断缩略图任务）。
         *
         * @return 是否仍有缺失（达到本批上限说明后面还有，需要下一轮继续）
         */
        private var fingerprintCursorId: Long = 0L
        private var lastCheckedId: Long = 0L

        private suspend fun backfillMissingFingerprints(allImages: List<com.dhhxfggg.pjm.data.model.FileEntity>): Boolean {
            // 游标轮转：即使后面有解码失败的图片或前列一直缺指纹，也不会每轮都从第 0 行重复检查同一段。
            val images =
                if (allImages.isEmpty()) {
                    allImages
                } else {
                    val from = allImages.indexOfFirst { it.id > fingerprintCursorId }.let { if (it < 0) 0 else it }
                    allImages.drop(from) + allImages.take(from)
                }
            var processed = 0
            for (e in images) {
                if (!ImageThumbnailGenerator.isEligible(e)) continue
                if (ImageFingerprintCache.hasFingerprint(context, e) &&
                    ImageFingerprintCache.hasGray32(context, e) &&
                    ImageFingerprintCache.hasVerifySignature(context, e)
                ) {
                    continue
                }
                if (processed >= FINGERPRINT_BATCH) {
                    fingerprintCursorId = lastCheckedId
                    return true
                }
                processed++
                lastCheckedId = e.id
                ImageThumbnailGenerator.ensureFingerprintFromCachedThumbnail(context, e)
            }
            fingerprintCursorId = 0L
            return false
        }
    }

/**
 * 缩略图同步的纯策略：退避节奏与批次筛选。
 *
 * 抽成独立对象是为了让这两条规则可被纯 JVM 测试直接验证 ——
 * 在测试里复制一份实现是防不住回归的（实现改错，副本照旧通过）。
 */
internal object ThumbnailSyncPolicy {
    /** 同一视频连续解码失败多少次后不再重试（避免每轮白解一遍） */
    const val MAX_DECODE_ATTEMPTS = 3

    /** 连续空转时的退避间隔：1.5s → 3s → 6s → 12s → 24s，上限 30s */
    fun backoffMs(rounds: Int): Long {
        if (rounds <= 1) return 1500L
        val shifted = 1500L shl (rounds - 1).coerceAtMost(5)
        return shifted.coerceAtMost(30_000L)
    }

    /**
     * 该视频本轮是否仍值得尝试。
     *
     * 必须参与**批次选取**而不只是收敛判定：视频列表顺序固定（lastModified 倒序），
     * 坏文件会一直排在队头；若只把上限用在收敛判定，40 个坏文件会永久占满每一批，
     * 后面的好视频一个都进不来，循环也永不收敛。
     */
    fun isEligible(
        relativePath: String,
        failedAttempts: Map<String, Int>,
    ): Boolean = (failedAttempts[relativePath] ?: 0) < MAX_DECODE_ATTEMPTS

    /**
     * 从「按既有序号排好的缺失列表」里挑出本轮该处理的批次。
     *
     * 先把达到失败上限的坏文件过滤掉，再取前 [batchSize] 个 —— 顺序不能反。
     * 反了（先 take 再过滤）就等于「坏文件继续占满每一个批次」。
     * 这是本同步任务最容易回归的一处，因此把整个决策收进这个纯函数，
     * 测试直接用真实列表（坏文件在队头、好文件在队尾）验证。
     *
     * @param orderedPaths 已按查询顺序排好的缺失缩略图的相对路径
     */
    fun selectBatch(
        orderedPaths: List<String>,
        failedAttempts: Map<String, Int>,
        batchSize: Int,
    ): List<String> =
        orderedPaths
            .filter { isEligible(it, failedAttempts) }
            .take(batchSize)

    /** 过滤之后是否还有值得重试的项（决定循环继续还是收敛） */
    fun hasRemaining(
        orderedPaths: List<String>,
        failedAttempts: Map<String, Int>,
    ): Boolean = orderedPaths.any { isEligible(it, failedAttempts) }
}
