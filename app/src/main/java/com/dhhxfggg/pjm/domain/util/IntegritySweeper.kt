package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 后台定期完整性抽查：静默执行，只报告不修改。
 *
 * 大容量存储长期使用会出现位翻转、坏块与断电写入中断造成的静默损坏，
 * 没有抽查就只能等到某天打不开文件才发现。
 *
 * 每 24 小时抽查一批文件：重新计算磁盘内容的哈希并与数据库记录比对，
 * 正常时完全静默，只有发现问题才提示。
 *
 * 边界固定：
 * - 不删除、不移动、不重写任何文件，只读取并报告
 * - 不自动修复，是否处理由用户决定
 * - 不阻塞启动，由调用方放入后台作用域
 *
 * 与设置页的手动「检查完整性」共用同一套判定规则（见 [isHashComparable]），
 * 避免两处结论互相矛盾。手动检查一次跑完全库，抽查每轮处理 500 个并滚动推进。
 */
object IntegritySweeper {
    /**
     * 串行化整轮抽查：游标与累计问题数都是读改写操作，并发两轮会互相覆盖，
     * 造成计数丢失或游标回退、同一批被反复抽查。冷启动自动抽查与手动触发可能重叠，
     * 因此用一把锁保证状态推进不交叉。
     */
    private val sweepMutex = Mutex()

    private const val PREFS = "pjm_integrity_prefs"
    private const val KEY_LAST_RUN = "last_run_at"
    private const val KEY_CURSOR = "cursor_path"
    private const val KEY_TOTAL_BAD = "total_bad"
    private const val KEY_LAST_SUMMARY = "last_summary"

    /** 每轮抽查的文件数：约 1GB 读取量，数秒完成，全库约 45 轮走完一圈 */
    const val BATCH_SIZE = 500

    /** 两次抽查的最小间隔（24 小时） */
    private const val MIN_INTERVAL_MS = 24L * 60 * 60 * 1000

    /** 等待用户操作结束时，两次轮询的间隔 */
    private const val BUSY_POLL_MS = 30_000L

    /**
     * 等待用户操作结束的最长时间，超时后照常执行。
     *
     * 抽查只读且低优先级，但不值得为「完全不打扰」而无限等待：只要有一个任务长期卡住，
     * 抽查就永远不会执行。宁可占用少量 IO，也必须跑起来。
     */
    private const val MAX_BUSY_WAIT_MS = 5 * 60 * 1000L

    private val _problems = MutableStateFlow<List<String>>(emptyList())

    /** 最近一轮发现的问题（文件名与原因），界面可订阅展示 */
    val problems: StateFlow<List<String>> = _problems.asStateFlow()

    /**
     * 判定一条 [com.dhhxfggg.pjm.data.model.FileEntity.contentHash] 能否用于字节级比对。
     *
     * 只要这一列存着 MD5 就能比，**包括视频**。
     *
     * ### 曾经按文件名排除视频，为什么必须去掉
     * 旧规则是「视频文件一律不按 MD5 比对」，理由是视频大、逐字节读代价高。
     * 代价是：视频永远进 `unchecked` 桶，而 `unchecked` 的补救动作（补建指纹）
     * 写的正是 MD5 —— 写完了仍被这条规则挡住，仍然判为「不可比」。
     * 于是用户点「补建指纹」任意多次，弹窗里的「N 个未参与校验」一个都不减少，
     * 按钮永远不收敛，等于给了个看起来能点、实际无效的解法。
     *
     * 视频恰恰是最容易损坏、最需要校验的类型。校验代价由发起方决定：
     * 手动检查是用户主动点的（有进度条、可取消），后台抽查每轮只取 500 个。
     *
     * 规则只在此处定义，`CabinetScanner.checkIntegrity` 复用同一判定，避免两处漂移。
     */
    fun isHashComparable(contentHash: String?): Boolean {
        if (contentHash == null) return false
        // 迁移前历史数据可能把感知指纹挤进了这一列；那不是 MD5，比了必然「全部损坏」
        return !contentHash.startsWith(CabinetScanner.VIDEO_FP_PREFIX)
    }

    /**
     * 抽查结果。
     *
     * @param wrapped 本轮是否走完一整圈并回到列表开头
     */
    data class Report(
        val checked: Int,
        val missing: Int,
        val corrupted: Int,
        val totalBad: Long,
        val wrapped: Boolean,
        val problems: List<String>,
        /** 本轮因读取失败（IO 错误 / 文件被占用）而跳过、未做结论的文件数 */
        val skipped: Int = 0,
        /** 本轮因没有可比指纹（从未建立内容指纹）而未参与比对的文件数 */
        val noFingerprint: Int = 0,
    )

    /**
     * 距上次抽查超过 [MIN_INTERVAL_MS] 时才执行。
     *
     * @param now 当前时间，可注入：生产代码用默认值，测试必须显式传入，
     *   否则门控逻辑依赖宿主机时钟，在不同环境（尤其 Robolectric）下结果不确定
     * @return 未到期返回 null，否则返回本轮结果
     */
    suspend fun sweepIfDue(
        context: Context,
        fileDao: FileDao,
        now: Long = System.currentTimeMillis(),
    ): Report? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastRun = prefs.getLong(KEY_LAST_RUN, 0L)
        val elapsed = now - lastRun

        // 只在「上次抽查确实在过去且不足 24 小时」时跳过。
        //
        // 必须显式排除 lastRun 位于未来的情况：那时 elapsed 为负，恒小于间隔下限，
        // 抽查会被永久锁死。改系统时间、跨时区或时钟回退一次即触发，且完全静默。
        // 因此未来时间戳一律视为需要重新执行。
        val notDue = lastRun in 1..now && elapsed < MIN_INTERVAL_MS
        if (notDue) return null

        // 先写时间戳再执行：中途被杀也不会每次启动都重跑。
        // 用 apply() 而非 commit()：后者同步写盘并阻塞 IO 线程，返回值也未被检查。
        // 最坏情况是进程恰好在此处被杀导致下次多跑一轮，而抽查只读且幂等，代价可接受。
        prefs.edit().putLong(KEY_LAST_RUN, now).apply()
        return sweep(context, fileDao)
    }

    /**
     * 执行一轮抽查；游标与累计问题数持久化，下次从断点继续。
     */
    suspend fun sweep(
        context: Context,
        fileDao: FileDao,
    ): Report =
        sweepMutex.withLock {
            withContext(Dispatchers.IO) {
                // 让位用户操作：抽查不紧急，不与导入、删除抢 IO；等待上限见 [MAX_BUSY_WAIT_MS]
                var waited = 0L
                while (CabinetManager.isOperationActive && waited < MAX_BUSY_WAIT_MS) {
                    delay(BUSY_POLL_MS)
                    waited += BUSY_POLL_MS
                }

                // 逐分类取，不把全库读进内存（#66）：
                // 旧实现 getAllFiles().first() 一次读全库实体，数万条时峰值数十 MB。
                val all = mutableListOf<FileEntity>()
                CabinetManager.CATEGORIES.forEach { cat ->
                    currentCoroutineContext().ensureActive()
                    all.addAll(fileDao.getFilesByCategoryOnce(cat))
                }
                if (all.isEmpty()) return@withContext Report(0, 0, 0, 0, false, emptyList())

                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                // 只排序一次，随后用 subList 取窗口：排序后接 drop/take 会把整表额外复制两遍，
                // 数万行时内存峰值与 GC 停顿都会升高；subList 返回视图，不复制。
                val sorted = all.sortedBy { it.relativePath }
                val cursor = prefs.getString(KEY_CURSOR, null)
                // 按 relativePath 排序后定位游标，不依赖列表的原始顺序
                val start =
                    if (cursor == null) {
                        0
                    } else {
                        sorted.indexOfFirst { it.relativePath > cursor }.let { if (it < 0) 0 else it }
                    }

                val batch = sorted.subList(start, minOf(start + BATCH_SIZE, sorted.size))
                var missing = 0
                var corrupted = 0
                var skipped = 0
                // 无指纹（从未建立内容指纹）的文件单独计数：
                // 它们一个字节都没比对过，却会被算进「抽查 N 个」里，覆盖率虚高（#64）。
                var noFingerprint = 0
                val problems = mutableListOf<String>()

                batch.forEach { entity ->
                    val file = CabinetManager.getFileFromEntity(context, entity)
                    if (!file.exists()) {
                        missing++
                        problems += "${entity.name} ｜ 文件已丢失"
                        return@forEach
                    }
                    if (isHashComparable(entity.contentHash)) {
                        val actual = CabinetScanner.calculateHash(file)
                        when {
                            // null 表示读取失败（瞬时 IO 错误或文件被占用），不代表内容变化；
                            // 直接与已存哈希比较恒为不相等，会把健康文件误报为已损坏
                            actual == null -> {
                                skipped++
                                PjmLogger.w("IntegritySweeper", "跳过 ${entity.name}：读取失败，无法计算哈希")
                            }
                            actual != entity.contentHash -> {
                                corrupted++
                                problems += "${entity.name} ｜ 内容不一致（可能已损坏）"
                            }
                        }
                    } else {
                        // 没有可比的指纹（contentHash 为 null）：本轮没有对它做任何结论，
                        // 不能计入「已抽查」。视频若有感知指纹也算「未按字节校验」——
                        // 感知指纹只证明内容特征相似，不证明一字节没坏。
                        noFingerprint++
                    }
                }
                // 真正比对过的数量 = 本批 − 丢失 − 无指纹
                val actuallyChecked = batch.size - missing - noFingerprint

                val wrapped = start + batch.size >= sorted.size
                val totalBad = prefs.getLong(KEY_TOTAL_BAD, 0L) + missing + corrupted
                val summary =
                    "抽查 ${batch.size} 个（实际比对 $actuallyChecked），丢失 $missing，损坏 $corrupted" +
                        (if (skipped > 0) "，跳过 $skipped（读取失败）" else "") +
                        (if (noFingerprint > 0) "，另有 $noFingerprint 个无指纹未比对" else "") +
                        (if (wrapped) "（已完成一整轮，游标归零）" else "")

                // 本函数整体运行在 Dispatchers.IO，apply() 不会落到主线程；
                // 游标丢失最多重抽一批，不值得为同步写盘再阻塞 IO 线程
                prefs
                    .edit()
                    .putString(KEY_CURSOR, if (wrapped) null else batch.lastOrNull()?.relativePath)
                    .putLong(KEY_TOTAL_BAD, totalBad)
                    .putString(KEY_LAST_SUMMARY, summary)
                    .apply()

                _problems.value = problems

                PjmLogger.i(
                    "IntegritySweeper",
                    "完整性抽查：$summary（累计 $totalBad）",
                )
                problems.take(20).forEach { PjmLogger.w("IntegritySweeper", "  · $it") }

                Report(batch.size, missing, corrupted, totalBad, wrapped, problems, skipped, noFingerprint)
            }
        }

    /** 上次抽查的可读摘要（供设置页展示），没有则返回 null */
    fun lastSummary(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LAST_SUMMARY, null)
    }

    /** 累计发现的问题数 */
    fun totalBad(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_TOTAL_BAD, 0L)
    }
}
