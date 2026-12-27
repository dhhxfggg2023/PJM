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
import kotlinx.coroutines.flow.first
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

            /** 空闲预计算查重 MD5 时每轮最多读多少张图，避免长时间独占 IO */
            const val HASH_PRECOMPUTE_BATCH = 40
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

        /** 按 id 游标推进的候选页大小：有界，避免每轮把数万行分类整表物化 */
        private val SCAN_PAGE_SIZE = 400

        /** 图片 / 视频两类各自独立的扫描游标（last id），新入库文件 id 更大，后续轮次会扫到 */
        private var imageCursorId = 0L
        private var videoCursorId = 0L
        private var fingerprintCursorId = 0L
        private var lastCheckedId = 0L
        private var lastOrphanSweepAt = 0L
        private var hashCursorId = 0L

        /**
         * 执行一轮有界对齐：按 id 游标取一页候选，生成缺失缩略图并推进游标。
         *
         * @return true 表示仍有未对齐项，需要下一轮继续；false 表示已对齐到末尾
         */
        private suspend fun syncOnce(): Boolean {
            if (CabinetManager.isOperationActive) return false

            val now = System.currentTimeMillis()
            // 孤儿缩略图/指纹清扫：低频执行（30 分钟一次），清扫时才会列举目录与完整白名单
            val sweepDue = now - lastOrphanSweepAt > FINGERPRINT_SWEEP_INTERVAL_MS
            if (sweepDue) {
                lastOrphanSweepAt = now
                cleanupOrphans()
            }

            val imagePage = fileDao.getFilesByCategoryPage(CabinetManager.CAT_IMAGES, imageCursorId, SCAN_PAGE_SIZE)
            val videoPage = fileDao.getFilesByCategoryPage(CabinetManager.CAT_VIDEOS, videoCursorId, SCAN_PAGE_SIZE)
            val biliPage = fileDao.getFilesByCategoryPage(CabinetManager.CAT_BILI_VIDEOS, videoCursorId, SCAN_PAGE_SIZE)
            val images = imagePage.filter { ThumbnailCache.canGenerateThumbnail(it) }
            val videoCandidates = (videoPage + biliPage).sortedBy { it.id }
            val targets = images + videoCandidates
            val pageEndId = targets.maxOfOrNull { it.id } ?: 0L

            val missing =
                targets.filter { entity ->
                    if (ThumbnailCache.hasThumbnail(context, entity)) {
                        false
                    } else {
                        val attempts = failedAttempts[entity.relativePath] ?: 0
                        attempts < ThumbnailSyncPolicy.MAX_DECODE_ATTEMPTS
                    }
                }
            val generated = AtomicInteger(0)
            coroutineScope {
                missing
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
                                            failedAttempts.remove(entity.relativePath)
                                        } else {
                                            failedAttempts[entity.relativePath] = (failedAttempts[entity.relativePath] ?: 0) + 1
                                        }
                                    } catch (_: Exception) {
                                        failedAttempts[entity.relativePath] = (failedAttempts[entity.relativePath] ?: 0) + 1
                                    }
                                }
                            }
                        }
                    }.awaitAll()
            }
            if (generated.get() > 0) idleRounds = 0

            // 仅当本页确实读到行时推进游标；页末 0 行意味着到达分类末尾，回到 0 等待新文件
            val advanced = pageEndId > 0L
            if (advanced) {
                imageCursorId = imagePage.maxOfOrNull { it.id } ?: imageCursorId
                videoCursorId = videoCandidates.maxOfOrNull { it.id } ?: videoCursorId
            } else {
                imageCursorId = 0L
                videoCursorId = 0L
                failedAttempts.keys.retainAll(targets.mapTo(HashSet()) { it.relativePath })
            }

            // 有界回填感知指纹（每轮最多 FINGERPRINT_BATCH 张，游标推进）
            val fingerprintsPending = backfillMissingFingerprints(images)
            // 空闲预计算查重 MD5（开关开启时才有界推进；关闭则只在查重时需要才算）
            val hashesPending = precomputeMissingContentHashes()
            return advanced || missing.isNotEmpty() || fingerprintsPending || hashesPending
        }

        /** 低频精确清扫：列一次缩略图目录与指纹目录，删掉不再属于库的孤儿 */
        private suspend fun cleanupOrphans() {
            try {
                val thumbDir = ThumbnailCache.thumbDir(context)
                val validThumbs = HashSet<String>(4096)
                for (category in listOf(CabinetManager.CAT_IMAGES, CabinetManager.CAT_VIDEOS, CabinetManager.CAT_BILI_VIDEOS)) {
                    var cursor = 0L
                    while (true) {
                        val page = fileDao.getFilesByCategoryPage(category, cursor, SCAN_PAGE_SIZE)
                        if (page.isEmpty()) break
                        page.forEach { validThumbs.add(ThumbnailCache.thumbName(it)) }
                        cursor = page.maxOf { it.id }
                    }
                }
                thumbDir.listFiles()?.forEach { f ->
                    if (f.name.endsWith(".tmp")) return@forEach
                    if (f.name !in validThumbs) runCatching { f.delete() }
                }
            } catch (_: Exception) {
            }
            try {
                var cursor = 0L
                val validFingerprints = HashSet<String>(4096)
                while (true) {
                    val page = fileDao.getFilesByCategoryPage(CabinetManager.CAT_IMAGES, cursor, SCAN_PAGE_SIZE)
                    if (page.isEmpty()) break
                    page.forEach { validFingerprints.addAll(ImageFingerprintCache.fingerprintFileNames(it)) }
                    cursor = page.maxOf { it.id }
                }
                ImageFingerprintCache.fingerprintDir(context).listFiles()?.forEach { f ->
                    if (f.name.endsWith(".tmp")) return@forEach
                    if (f.name !in validFingerprints) runCatching { f.delete() }
                }
            } catch (_: Exception) {
            }
        }

        private fun backfillMissingFingerprints(images: List<com.dhhxfggg.pjm.data.model.FileEntity>): Boolean {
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

        /**
         * 空闲时预计算查重用的 MD5（[FileEntity.contentHash]）。
         * 只处理图片分类中尚未建立 MD5 的条目，每轮有界推进，且随时让位于用户操作。
         * 回写同时带上 size/lastModified，保证查重时 [CabinetScanner.reusableContentHash]
         * 能直接复用，不必再逐张现算。
         */
        private suspend fun precomputeMissingContentHashes(): Boolean {
            val enabled =
                runCatching {
                    SettingsManager
                        .productionStore(context)
                        .data
                        .first()
                        .read(SettingKeys.IDLE_HASH_PRECOMPUTE) ?: false
                }.getOrDefault(false)
            if (!enabled) {
                hashCursorId = 0L
                return false
            }
            var processed = 0
            var nextCursor = hashCursorId
            while (processed < HASH_PRECOMPUTE_BATCH) {
                if (CabinetManager.isOperationActive) break
                val page = fileDao.getFilesByCategoryPage(CabinetManager.CAT_IMAGES, nextCursor, SCAN_PAGE_SIZE)
                if (page.isEmpty()) {
                    hashCursorId = 0L
                    return false
                }
                for (entity in page) {
                    nextCursor = entity.id
                    if (!entity.contentHash.isNullOrBlank()) continue
                    if (CabinetManager.isOperationActive) break
                    processed++
                    val file = CabinetManager.getFileFromEntity(context, entity)
                    if (!file.exists() || file.length() <= 0L) continue
                    val sizeBefore = file.length()
                    val mtimeBefore = file.lastModified()
                    val hash = CabinetScanner.calculateHash(file) ?: continue
                    val sizeAfter = file.length()
                    val mtimeAfter = file.lastModified()
                    if (sizeAfter != sizeBefore || mtimeAfter != mtimeBefore) continue
                    fileDao.updateHashesAndDiskFacts(
                        relativePath = entity.relativePath,
                        contentHash = hash,
                        perceptualHash = entity.perceptualHash,
                        size = sizeAfter,
                        lastModified = mtimeAfter,
                    )
                    if (processed >= HASH_PRECOMPUTE_BATCH) break
                }
                if (processed >= HASH_PRECOMPUTE_BATCH) break
            }
            hashCursorId = nextCursor
            return true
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
