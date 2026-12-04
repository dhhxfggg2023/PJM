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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    fun syncDatabase() {
        scope.launch {
            // 同一任务防连点，不同任务可并行
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_SYNC)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                return@launch
            }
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 必须接住：viewModelScope 没有 CoroutineExceptionHandler，只靠 try/finally 时
                // 异常会一路冒泡到线程默认处理器并闪退。重建索引要读几千个文件、写几万行数据库，
                // IO 错误与 OOM 都真实存在。
                PjmLogger.e("CabinetMaintenance", "重建索引失败: ${e.javaClass.simpleName}", e as? Exception)
                CabinetManager.updateProgress(0f, app.getString(R.string.error_processing_failed, e.message.orEmpty()), taskId = CabinetManager.TASK_SYNC, isError = true)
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
     * @param onResult 回调结果；**null 表示检查未完成**（任务被占用或读取失败）。
     *   不能用空 Map 代替：空 Map 在界面上等于「一切正常」，
     *   而检查崩溃被呈现成「一切正常」是方向性错误（#155）。
     */
    fun checkIntegrity(onResult: (Map<String, List<FileEntity>>?) -> Unit) {
        scope.launch {
            // 同一任务防连点，不同任务可并行
            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_INTEGRITY)) {
                AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress))
                onResult(null)
                return@launch
            }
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
                throw e
            } catch (e: Throwable) {
                // 完整性检查要读全库文件哈希，任何 IO 异常都不能变成闪退；
                // 失败时返回空结果，界面据此显示「没有发现问题」，而不是卡在进度条上。
                PjmLogger.e("CabinetMaintenance", "完整性检查失败: ${e.javaClass.simpleName}", e as? Exception)
                // 崩溃不是「一切正常」：回调 null，让界面明确说「检查未完成」（#155）
                onResult(null)
            } finally {
                CabinetManager.endOperation(CabinetManager.TASK_INTEGRITY)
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
