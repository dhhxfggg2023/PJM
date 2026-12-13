package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 后台增量补齐内容指纹（MD5）：只在设备空闲时慢速推进，跑完为止。
 *
 * ### 为什么需要它（而不是只靠用户点「补建指纹」）
 * 「完整性校验」对没有 MD5 的文件只能报「未参与校验」。改造前这类文件的来源是**源源不断**的：
 * 所有入库路径都写 `contentHash = null`，只靠「从电脑取回」那一条异步补算。
 * 结果就是每次导入都新增几个「无指纹」条目，用户看到的未覆盖数只增不减 ——
 * 一个正常使用的 App 不该要求用户定期手动点按钮来维护自己的索引。
 *
 * 现在入库时已经顺手算好 MD5（见 [CabinetManager.digestFileToEntity]），
 * 这里兜住**历史数据**与**算失败的那部分**：
 * 断点续跑、每轮让位给用户操作、进程被杀也不丢进度（进度就是数据库本身）。
 *
 * ### 边界
 * - 只写 `contentHash` 一列，不动 `perceptualHash`、不删除任何文件
 * - 只在没有用户操作时推进；有任务在跑就等下一轮
 * - 每轮有上限，避免一次读几十 GB 把磁盘占满
 * - 全部补齐后自动停止，不再空转（进程重启后重新检查一次，通常立刻退出）
 */
object FingerprintBackfill {
    private const val TAG = "FingerprintBackfill"

    /** 每轮最多补多少个：几百 MB 量级的读取，几秒内结束，用户感知不到 */
    private const val BATCH_SIZE = 40

    /** 一次向数据库要多少行：留出「文件已不在磁盘上」被跳过的余量 */
    private const val PAGE_SIZE = 200

    /** 两批之间的间隔：给其他 IO 让出时间片，避免持续占用磁盘 */
    private const val BATCH_INTERVAL_MS = 3_000L

    /** 有用户操作时的轮询间隔 */
    private const val BUSY_POLL_MS = 20_000L

    /** 启动后延迟，让首屏与缩略图任务先跑 */
    private const val INITIAL_DELAY_MS = 8_000L

    /** 本轮失败路径上限：坏库/大量已删文件时不能让集合无限增长 */
    private const val MAX_FAILED_PATHS = 512

    /**
     * 进程内单飞标志。
     *
     * 与 [IntegritySweeper.sweepMutex] 同理：补齐是读改写操作（读一行、算、写回），
     * 两轮并发会把同一批文件重复读一遍，白耗 IO 与电量。
     */
    private val running = AtomicBoolean(false)

    /** 是否已经在跑（供设置页显示状态，不做控制） */
    val isRunning: Boolean get() = running.get()

    /**
     * 在后台发起一轮补齐。
     *
     * 已经在跑时直接返回：调用方（冷启动、库变化）可以随手触发，不必自己判重。
     *
     * @param onFinished 全部补齐后回调（补上的条数）；不保证被调用（进程被杀时不会）
     */
    fun start(
        context: Context,
        fileDao: FileDao,
        onFinished: (Int) -> Unit = {},
    ) {
        if (!running.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        MainApplication.applicationScope.launch {
            try {
                delay(INITIAL_DELAY_MS)
                backfillLoop(appContext, fileDao, onFinished)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 补齐是尽力而为的后台任务：任何异常都不能带走整个 applicationScope
                PjmLogger.w(TAG, "指纹补齐中断: ${e.javaClass.simpleName}", e as? Exception)
            } finally {
                running.set(false)
            }
        }
    }

    private suspend fun backfillLoop(
        context: Context,
        fileDao: FileDao,
        onFinished: (Int) -> Unit,
    ) {
        var total = 0
        // 这一轮里「拿不到文件 / 算不出哈希」的条目。它们仍然缺指纹，
        // 不排除掉的话下一批还会是同样的几十行 —— 那正是原来「一直空转」的来源。
        val failed = HashSet<String>()
        while (currentCoroutineContext().isActive) {
            // 让位：抽查与补齐都不该和导入、删除抢磁盘
            while (currentCoroutineContext().isActive && CabinetManager.isOperationActive) {
                delay(BUSY_POLL_MS)
            }
            if (!currentCoroutineContext().isActive) return

            val batch = nextBatch(fileDao, failed)
            if (batch.isEmpty()) {
                // 全部补齐：结束本轮。冷启动会再检查一次（通常立刻为空）。
                if (total > 0) PjmLogger.i(TAG, "指纹补齐完成：本次补上 $total 个")
                onFinished(total)
                return
            }
            val filled = fillBatch(context, fileDao, batch, failed)
            total += filled
            if (failed.size >= MAX_FAILED_PATHS) {
                PjmLogger.i(TAG, "本轮失败条目达到上限（${failed.size}），剩余留待下次启动")
                onFinished(total)
                return
            }
            if (filled == 0) {
                // 这一批一条都没补上：剩下的多半是「磁盘上已经没有」的条目。
                // 继续转只会每 3 秒重读同一批（旧实现就是这样无限空转的），本轮收工，
                // 下次启动再试 —— 那时文件可能已经被完整性检查清理掉了。
                PjmLogger.i(TAG, "本轮没有可补的条目（文件可能已不在磁盘上），等下次启动再试")
                onFinished(total)
                return
            }
            CabinetManager.triggerRefresh()
            delay(BATCH_INTERVAL_MS)
        }
    }

    /**
     * 取下一批缺 MD5 的条目。
     *
     * 用定向 SQL + 键集分页，而不是「逐分类整表读进来再筛」：
     * 后者在四万行的库上每 3 秒分配四万个实体，只为挑 40 行。
     *
     * @param failed 本轮已知补不上的条目（磁盘上不存在），跳过它们，避免反复取同一批
     */
    private suspend fun nextBatch(
        fileDao: FileDao,
        failed: Set<String>,
    ): List<FileEntity> {
        val out = ArrayList<FileEntity>(BATCH_SIZE)
        var cursor = 0L
        while (out.size < BATCH_SIZE) {
            currentCoroutineContext().ensureActive()
            val page =
                runCatching {
                    fileDao.getFilesMissingContentHash(
                        afterId = cursor,
                        perceptualPrefix = CabinetScanner.VIDEO_FP_PREFIX,
                        prefixLength = CabinetScanner.VIDEO_FP_PREFIX.length,
                        limit = PAGE_SIZE,
                    )
                }.getOrElse { emptyList() }
            if (page.isEmpty()) break
            cursor = page.last().id
            page.forEach { e ->
                if (out.size < BATCH_SIZE && e.relativePath !in failed) out.add(e)
            }
            // 页没取满 = 已经到底
            if (page.size < PAGE_SIZE) break
        }
        return out
    }

    /** 补一批；返回成功写入的条数。补不上的记进 [failed]，本轮不再重复尝试 */
    private suspend fun fillBatch(
        context: Context,
        fileDao: FileDao,
        batch: List<FileEntity>,
        failed: MutableSet<String>,
    ): Int {
        var ok = 0
        batch.forEach { entity ->
            currentCoroutineContext().ensureActive()
            val file = runCatching { CabinetManager.getFileFromEntity(context, entity) }.getOrNull()
            // 文件不在磁盘上：补不了，留给完整性校验报「丢失」。这里不写任何东西。
            if (file == null || !file.isFile) {
                failed.add(entity.relativePath)
                return@forEach
            }
            val hash = CabinetScanner.calculateHash(file)
            if (hash == null) {
                failed.add(entity.relativePath)
                return@forEach
            }
            // 只写 contentHash 一列：perceptualHash 是查重的产物，不该被这里覆盖。
            // 用定向 UPDATE 而不是整行 upsert —— 算指纹期间用户可能已经删了这个文件，
            // upsert 会把刚删掉的行重新插回去，变成「有行、无文件」的幽灵条目。
            runCatching { fileDao.updateContentHash(entity.relativePath, hash) }
                .onSuccess { ok++ }
                .onFailure { failed.add(entity.relativePath) }
        }
        return ok
    }
}
