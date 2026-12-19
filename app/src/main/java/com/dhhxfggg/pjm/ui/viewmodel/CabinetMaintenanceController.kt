package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.*
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * 库维护类长任务的控制器：查重、删除重复、重建索引、完整性校验。
 *
 * 从 SettingsViewModel 中拆出。这些操作的共同点是独占一条 [CabinetManager] 任务进度条、
 * 跑在 IO 线程池、需要处理用户取消；与「设置项读写」混在一个类里时，
 * 改一个设置开关也得在几百行长任务代码里找位置。
 *
 * 状态通过 [duplicateFiles] 暴露，ViewModel 直接并进自己的 uiState；UI 调用契约不变。
 *
 * @param app Application（用于 getString）
 * @param fileDao 数据库访问
 * @param repository 完整性校验的仓储
 * @param scope 协程作用域（通常传 viewModelScope）
 */
class CabinetMaintenanceController(
    private val app: Application,
    private val fileDao: FileDao,
    private val repository: FileRepository,
    private val scope: CoroutineScope,
) {
    private val _duplicateFiles = MutableStateFlow<List<DuplicateGroup>?>(null)
    val duplicateFiles: StateFlow<List<DuplicateGroup>?> = _duplicateFiles.asStateFlow()

    /**
     * 查重（单任务、单进度条、分阶段着色）。
     *
     * 两个阶段共用 [CabinetManager.TASK_DUPLICATES] 一条进度条：若拆成两个 taskId，
     * 顶部会并排出现两条进度条，第一条到 100% 消失、第二条从 0% 重新起跳，
     * 用户看到「刚满又归零」，会以为第一轮白跑了。
     *
     * 分段区间固定如下：
     *   精确查重（MD5 / 视频指纹）  0%  → 45%
     *   图片感知指纹计算            45% → 75%
     *   候选对比对（dHash/灰度/像素） 75% → 92%
     *   分组收尾                    92% → 100%
     * 进度严格单调递增，每阶段结束显式打点，不回跳也不长时间停顿。
     */
    fun scanForDuplicates() {
        scope.launch(CabinetManager.PjmDispatchers.IO) {
            // 导入/删除等重活在跑时不与之抢 IO：查重要读全库文件算指纹+比对，
            // 与压缩包导入同时跑会让两边都慢数倍。放在自己占位之前，避免挡住自己。
            if (CabinetManager.isOperationActive) {
                PjmLogger.i("CabinetMaintenance", "查重让位于进行中的操作")
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                return@launch
            }
            // 同一任务防连点，不同任务（如删除）可并行；整个查重跑在 IO 线程池，避免阻塞主线程
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_DUPLICATES)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                return@launch
            }
            try {
                fun report(
                    progress: Float,
                    message: String,
                ) {
                    CabinetManager.updateProgress(
                        progress = progress,
                        message = message,
                        taskId = CabinetManager.TASK_DUPLICATES,
                        stages = DUP_STAGE_BOUNDS,
                    )
                }

                // 阶段 1：精确查重（MD5 完全一致 + 视频感知指纹）—— 0% → 45%
                report(0f, app.getString(R.string.status_analyzing_duplicates))
                val exactDuplicates =
                    CabinetManager.findDuplicateFiles(app, fileDao) { progress: Float ->
                        report(0.45f * progress, app.getString(R.string.status_calculating_fingerprints))
                    }
                report(0.45f, app.getString(R.string.status_analyzing_duplicates))

                // 阶段 2/3/4：图片感知查重。findSimilarImages 的内部进度：
                //   0.0 – 0.6 指纹计算 → 45%–75%；0.6 – 0.8 候选比对 → 75%–92%；
                //   0.8 – 1.0 分组收尾 → 92%–100%（扫描器在比对结束后打点 0.9f）。
                val similarImages =
                    CabinetManager.findSimilarImages(app, fileDao) { progress: Float ->
                        when {
                            progress <= 0.6f ->
                                report(
                                    0.45f + 0.30f * (progress / 0.6f),
                                    app.getString(R.string.status_calculating_image_fingerprints),
                                )

                            progress <= 0.8f ->
                                report(
                                    0.75f + 0.17f * ((progress - 0.6f) / 0.2f),
                                    app.getString(R.string.status_comparing_images),
                                )

                            else ->
                                report(
                                    0.92f + 0.08f * ((progress - 0.8f) / 0.2f),
                                    app.getString(R.string.status_grouping_duplicates),
                                )
                        }
                    }

                // 被用户取消时不弹结果窗，否则会被误读成「查完无重复」
                if (CabinetManager.isTaskCancelled(CabinetManager.TASK_DUPLICATES)) {
                    PjmLogger.i("CabinetMaintenance", "查重已取消，不展示结果")
                    return@launch
                }
                report(1f, app.getString(R.string.status_all_tasks_complete))
                // 让进度条在 100% 停留片刻再弹结果窗：两者同帧出现时看不出完成感
                delay(300.milliseconds)
                // 合并分组：精确查重组与图片感知组的文件不重叠，可直接拼接
                _duplicateFiles.value = exactDuplicates + similarImages
            } catch (e: CancellationException) {
                // 用户取消：静默结束，不弹错误
                PjmLogger.i("CabinetMaintenance", "查重已取消: ${e.message}")
            } catch (e: Throwable) {
                // 捕获 Throwable（含 OOM）：查重异常不崩溃，清理进度后返回
                PjmLogger.e("CabinetMaintenance", "查重异常: ${e.javaClass.simpleName}: ${e.message}", e as? Exception)
            } finally {
                CabinetManager.clearProgress(CabinetManager.TASK_DUPLICATES)
                CabinetManager.endOperation(CabinetManager.TASK_DUPLICATES)
            }
        }
    }

    /**
     * 重建索引。
     *
     * @param onFinished 结束回调：true = 重建完成，false = 失败或被杀。默认空实现 ——
     *   单纯「点一下重建」不需要知道结果，而「修复后重新校验」必须等它真的结束。
     */
    fun syncDatabase(onFinished: (Boolean) -> Unit = {}) {
        scope.launch {
            // 与查重/完整性检查同一规则：导入等重活在跑时不与之抢 IO。
            // 放在自己占位之前，避免把自己也挡住。
            if (CabinetManager.isOperationActive) {
                PjmLogger.i("CabinetMaintenance", "重建索引让位于进行中的操作")
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                onFinished(false)
                return@launch
            }
            // 同一任务防连点，不同任务可并行
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_SYNC)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                onFinished(false)
                return@launch
            }
            CabinetManager.registerTaskJob(CabinetManager.TASK_SYNC, currentCoroutineContext().job)
            try {
                CabinetManager.updateProgress(0.1f, app.getString(R.string.status_syncing_fast), taskId = CabinetManager.TASK_SYNC)
                CabinetManager.fullSyncDatabase(app, fileDao) { progress: Float ->
                    CabinetManager.updateProgress(
                        progress,
                        app.getString(R.string.status_indexing_files),
                        taskId = CabinetManager.TASK_SYNC,
                    )
                }
                CabinetManager.updateProgress(1.0f, app.getString(R.string.status_sync_complete), taskId = CabinetManager.TASK_SYNC)
                delay(800.milliseconds)
                CabinetManager.clearProgress(CabinetManager.TASK_SYNC)
                onFinished(true)
            } catch (e: CancellationException) {
                onFinished(false)
                throw e
            } catch (e: Throwable) {
                // 必须接住：viewModelScope 没有 CoroutineExceptionHandler，只靠 try/finally 时
                // 异常会一路冒泡到线程默认处理器并闪退。重建索引要读几千个文件、写几万行数据库，
                // IO 错误与 OOM 都真实存在。
                PjmLogger.e("CabinetMaintenance", "重建索引失败: ${e.javaClass.simpleName}", e as? Exception)
                CabinetManager.updateProgress(0f, app.getString(R.string.error_processing_failed, e.message.orEmpty()), taskId = CabinetManager.TASK_SYNC, isError = true)
                onFinished(false)
            } finally {
                CabinetManager.endOperation(CabinetManager.TASK_SYNC)
            }
        }
    }

    fun clearDuplicateState() {
        _duplicateFiles.value = null
    }

    fun performDeleteDuplicates(entities: List<FileEntity>) {
        _duplicateFiles.value = null
        scope.launch {
            if (CabinetManager.isOperationActive) {
                PjmLogger.i("CabinetMaintenance", "清理重复让位于进行中的操作")
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                return@launch
            }
            // 同一任务（删除）防连点，不同任务（如查重）可并行
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_DELETE)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                return@launch
            }
            try {
                CabinetManager.updateProgress(0.5f, app.getString(R.string.status_cleaning_duplicates), taskId = CabinetManager.TASK_DELETE)
                CabinetManager.deleteFiles(app, entities.map { it.relativePath }, fileDao)
                CabinetManager.updateProgress(1.0f, app.getString(R.string.status_all_tasks_complete), taskId = CabinetManager.TASK_DELETE)
                delay(1000.milliseconds)
                CabinetManager.clearProgress(CabinetManager.TASK_DELETE)
                CabinetManager.triggerRefresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 同 syncDatabase：删除失败（文件被占用、权限异常）不能让进程崩掉
                PjmLogger.e("CabinetMaintenance", "清理重复文件失败: ${e.javaClass.simpleName}", e as? Exception)
                CabinetManager.updateProgress(0f, app.getString(R.string.error_processing_failed, e.message.orEmpty()), taskId = CabinetManager.TASK_DELETE, isError = true)
            } finally {
                CabinetManager.endOperation(CabinetManager.TASK_DELETE)
            }
        }
    }

    /**
     * 执行完整性自检。
     *
     * ### 为什么这里必须登记 Job
     * 进度卡上的取消按钮调的是 `requestCancelTask`，它靠 `ensureActive()` 生效 ——
     * 而 `ensureActive()` 只在**协程被取消**时才抛。校验循环里只有它、没有标志检查，
     * 所以登记之前「取消」按了完全没反应：进度条照走，用户以为按钮坏了。
     * 登记后 [CabinetManager.requestCancelTask] 会直接取消这个协程，
     * 循环里的 `ensureActive()` 立刻抛出，取消就生效了。
     *
     * @param onResult 回调结果；**null 表示检查未完成**（任务被占用、读取失败或被取消）。
     *   不能用空 Map 代替：空 Map 在界面上等于「一切正常」，
     *   而检查崩溃被呈现成「一切正常」是方向性错误（#155）。
     */
    fun checkIntegrity(onResult: (IntegrityReport?) -> Unit) {
        scope.launch {
            // 与查重同理：导入期间不跑全库哈希校验，避免抢 IO 拖慢导入。
            if (CabinetManager.isOperationActive) {
                PjmLogger.i("CabinetMaintenance", "完整性检查让位于进行中的操作")
                AppNoticeBus.info(title = app.getString(R.string.toast_operation_in_progress))
                onResult(null)
                return@launch
            }
            // 同一任务防连点，不同任务可并行
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_INTEGRITY)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                onResult(null)
                return@launch
            }
            // 必须在 tryBeginOperation 之后立刻登记：再晚一步，用户在这个窗口里
            // 点取消就丢掉了（标志会被 tryBeginOperation 清掉，Job 又还没登记）。
            CabinetManager.registerTaskJob(CabinetManager.TASK_INTEGRITY, currentCoroutineContext().job)
            try {
                CabinetManager.updateProgress(
                    0f,
                    app.getString(R.string.status_starting_integrity_check),
                    taskId = CabinetManager.TASK_INTEGRITY,
                )
                val results =
                    repository.performIntegrityCheck {
                        CabinetManager.updateProgress(
                            it,
                            app.getString(R.string.status_verifying_fingerprints),
                            taskId = CabinetManager.TASK_INTEGRITY,
                        )
                    }
                CabinetManager.clearProgress(CabinetManager.TASK_INTEGRITY)
                onResult(results)
            } catch (e: CancellationException) {
                // 用户主动取消：明确告诉他「没查完」，而不是静默消失让他以为查过了。
                // 这里不能再抛出去 —— 抛出去 viewModelScope 会把它当成正常结束，
                // 界面既没有结果也没有提示，等于「点了没反应」。
                PjmLogger.i("CabinetMaintenance", "完整性检查已取消")
                CabinetManager.clearProgress(CabinetManager.TASK_INTEGRITY)
                AppNoticeBus.info(title = app.getString(R.string.toast_integrity_cancelled))
                onResult(null)
            } catch (e: Throwable) {
                // 完整性检查要读全库文件哈希，任何 IO 异常都不能变成闪退；
                // 失败时返回 null，界面据此显示「检查未完成」，而不是卡在进度条上。
                PjmLogger.e("CabinetMaintenance", "完整性检查失败: ${e.javaClass.simpleName}", e as? Exception)
                // 崩溃不是「一切正常」：回调 null，让界面明确说「检查未完成」（#155）
                CabinetManager.clearProgress(CabinetManager.TASK_INTEGRITY)
                onResult(null)
            } finally {
                CabinetManager.endOperation(CabinetManager.TASK_INTEGRITY)
            }
        }
    }

    /**
     * 「立即修复」：重建索引，然后**自动重新校验**并把剩余问题报回来。
     *
     * 重建索引只能修「文件还在、索引丢了」这一类；文件真的被删掉的情况它修不了。
     * 修完必须再查一次，用户才知道「我点了修复，到底好了没有」。
     * 否则弹窗关闭后界面毫无变化，用户只能猜 —— 「不完整但没有真实解决办法」
     * 说的就是这件事。
     *
     * ### 为什么要区分「超时」与「失败」
     * 两者对用户意味着完全不同的下一步：超时是「还没跑完，等一会儿自己会好」，
     * 失败是「这条路走不通，别在这儿反复点」。以前两种情况都只回 null，
     * 界面只能说一句「检查未完成」，用户分不清该等还是该换个办法，只能重复点击。
     *
     * @param onResult 重新校验的结果；[RepairOutcome] 明确说明没跑成时是哪一种
     */
    fun syncDatabaseThenRecheck(onResult: (RepairOutcome) -> Unit) {
        // 直接等重建索引的回调，而不是轮询进度列表：
        // 那个列表在任务收尾时会被 endOperation 立刻移除，轮询窗口里根本看不到错误标志，
        // 「重建失败」与「重建还在跑」在轮询视角下一样，只能等它超时。
        syncDatabase { ok ->
            if (!ok) {
                onResult(RepairOutcome.Failed)
                return@syncDatabase
            }
            // 索引刚写完，稍等一拍让数据库事务落盘，避免校验读到中间态
            scope.launch {
                delay(300.milliseconds)
                checkIntegrity { results ->
                    onResult(if (results == null) RepairOutcome.CheckFailed else RepairOutcome.Done(results))
                }
            }
        }
    }

    /**
     * 为「未校验（unchecked）」的条目补算 MD5 指纹，让它们下次能被真正校验。
     *
     * ### 为什么需要这个动作
     * 完整性校验里 `unchecked` 桶装的是「`contentHash` 为 null」这一类 ——
     * 从没算过 MD5，一个字节都没校验。旧界面只显示一句「N 个条目未参与比对」，
     * 连一个能点的按钮都没有，用户看到「不完整」却完全无从下手。
     *
     * ### 为什么这个动作以前点了也没用
     * 两个 bug 叠在一起：
     * 1. 视频的 MD5 被查重覆盖成感知指纹（一列两义，见 [FileEntity.perceptualHash]），
     *    算上去下一轮查重又抹掉；
     * 2. `isHashComparable` 按文件名把视频整体排除，补算出来的 MD5 根本不参与比对。
     * 两者现在都修了：这一列只存 MD5，视频也参与字节级校验。
     *
     * 「读取失败」那类补算时同样可能失败，那就保持原状（下次再试），不假装成功。
     *
     * @param onDone 完成后回调（成功补算的条数、失败的条数）；失败项保持原状
     */
    fun computeMissingHashes(onDone: (ok: Int, failed: Int) -> Unit) {
        scope.launch {
            if (CabinetManager.isOperationActive) {
                PjmLogger.i("CabinetMaintenance", "补建指纹让位于进行中的操作")
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                onDone(0, 0)
                return@launch
            }
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_SYNC)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                onDone(0, 0)
                return@launch
            }
            // 登记 job：进度卡上的取消按钮按 taskId 找 job 来 cancel。
            // 不登记的话这个动作占着 TASK_SYNC 却取消不掉 ——
            // 用户点取消毫无反应，只能等它把几千个文件算完。
            CabinetManager.registerTaskJob(CabinetManager.TASK_SYNC, currentCoroutineContext().job)
            var ok = 0
            var failed = 0
            try {
                // 按「无限大的库」设计：只读「缺指纹」的行，一页一页来。
                // 原实现把全库实体读进来再 filter —— 四万行的库点一次「补建指纹」
                // 就分配几十 MB，而其中绝大多数行根本不缺指纹。
                val prefix = CabinetScanner.VIDEO_FP_PREFIX
                val totalTargets =
                    fileDao.countFilesMissingContentHash(
                        perceptualPrefix = prefix,
                        prefixLength = prefix.length,
                    )
                if (totalTargets <= 0) {
                    onDone(0, 0)
                    return@launch
                }
                var done = 0
                var afterId = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val page =
                        fileDao.getFilesMissingContentHash(
                            afterId = afterId,
                            perceptualPrefix = prefix,
                            prefixLength = prefix.length,
                            // 一页 100：足够摊销查询，又不会让一次点击占住几十 MB
                            limit = 100,
                        )
                    if (page.isEmpty()) break
                    for (entity in page) {
                        currentCoroutineContext().ensureActive()
                        CabinetManager.updateProgress(
                            done.toFloat() / totalTargets,
                            app.getString(R.string.status_computing_fingerprints, done, totalTargets),
                            taskId = CabinetManager.TASK_SYNC,
                        )
                        val file = runCatching { CabinetManager.getFileFromEntity(app, entity) }.getOrNull()
                        if (file == null || !file.exists() || !file.isFile) {
                            failed++
                            done++
                            continue
                        }
                        val hash = runCatching { CabinetScanner.calculateHash(file) }.getOrNull()
                        if (hash == null) {
                            // 读失败（文件被占用 / IO 错误）：保持原状，下次还能再试
                            failed++
                        } else {
                            // 只写 contentHash 一列，perceptualHash 原样保留。
                            // 定向 UPDATE 而非整行 upsert：算指纹期间用户可能已经删了这个文件，
                            // upsert 会把刚删掉的行重新插回去，变成「有行、无文件」的幽灵条目。
                            runCatching { fileDao.updateContentHash(entity.relativePath, hash) }
                                .onSuccess { ok++ }
                                .onFailure { failed++ }
                        }
                        done++
                    }
                    afterId = page.last().id
                }
                CabinetManager.updateProgress(1f, app.getString(R.string.status_sync_complete), taskId = CabinetManager.TASK_SYNC)
                delay(800.milliseconds)
                CabinetManager.clearProgress(CabinetManager.TASK_SYNC)
                if (totalTargets > 0) CabinetManager.triggerRefresh()
                onDone(ok, failed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                PjmLogger.e("CabinetMaintenance", "补算指纹失败: ${e.javaClass.simpleName}", e as? Exception)
                CabinetManager.clearProgress(CabinetManager.TASK_SYNC)
                onDone(ok, failed)
            } finally {
                CabinetManager.endOperation(CabinetManager.TASK_SYNC)
            }
        }
    }

    companion object {
        /**
         * 查重单条进度条的分段边界（累计百分比，最后一项必须是 1f）：
         * 精确查重 0–45% / 图片指纹 45–75% / 候选比对 75–92% / 分组收尾 92–100%。
         * 只在这里维护；UI 依据它把一条进度条切成彩色分段。
         */
        private val DUP_STAGE_BOUNDS = listOf(0.45f, 0.75f, 0.92f, 1f)
    }
}

/**
 * 「立即修复」的结局。
 *
 * ### 为什么要分两种失败
 * 它们对用户意味着不同的下一步，混成一个「没成功」只能让用户反复点：
 * - [Failed]：重建索引本身失败（IO 错误、空间不足）—— 再点一次也是同样结果，
 *   该去看日志或腾空间；
 * - [CheckFailed]：索引重建好了，但随后的校验跑不成（任务被别的操作占着）——
 *   等一会儿再点「检查完整性」就行。
 *
 * 只有这两种：重建索引跑太久不算失败。进度卡上有取消按钮，用户想停就停；
 * 「等太久」不该由代码替他判断，也不该编一个假的超时结局出来。
 */
sealed interface RepairOutcome {
    /** 重建 + 重新校验都跑完了，这是最新一次校验的结果 */
    data class Done(
        val results: IntegrityReport,
    ) : RepairOutcome

    /** 重建索引失败 */
    data object Failed : RepairOutcome

    /** 重建成功，但随后的重新校验跑不成 */
    data object CheckFailed : RepairOutcome
}
