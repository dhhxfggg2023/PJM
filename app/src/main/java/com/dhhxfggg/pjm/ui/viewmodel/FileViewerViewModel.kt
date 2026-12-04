package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil3.imageLoader
import coil3.memory.MemoryCache
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.CategoryListCache
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ThumbnailCache
import com.dhhxfggg.pjm.domain.util.CabinetManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds

/**
 * 文件列表中的一项：日期表头或文件本身。
 */
@Immutable
sealed class FileListItem {
    /**
     * 日期表头。
     *
     * @param date 该组的本地日历日期，已格式化
     */
    data class Header(
        val date: String,
    ) : FileListItem()

    /**
     * 文件行。
     *
     * @param file 文件实体
     */
    data class FileItem(
        val entity: FileEntity,
    ) : FileListItem()

    companion object {
        /**
         * 「本地日历日」桶键，与 [com.dhhxfggg.pjm.domain.util.FileUtils.formatFileTime]
         * 默认本地时区的 SimpleDateFormat 保持一致。
         *
         * 不能用 `floorDiv(lastModified, 86_400_000)` 按 UTC 切天：UTC+8 下本地 0–8 点的
         * 文件会被归到前一天，表头日期与文件显示日期自相矛盾，还会出现重复或缺表头。
         *
         * [cal] 由调用方复用，避免四万条文件每条都新建一个 Calendar。
         */
        internal fun localDayBucket(
            cal: Calendar,
            timestamp: Long,
        ): Long {
            cal.timeInMillis = timestamp
            return cal.get(Calendar.YEAR).toLong() * 10_000L +
                (cal.get(Calendar.MONTH) + 1) * 100L +
                cal.get(Calendar.DAY_OF_MONTH)
        }
    }
}

/**
 * 文件库页面的界面状态。
 *
 * @property isBatchMode 是否处于多选批处理模式
 */
@Immutable
data class FileViewerUiState(
    val isBatchMode: Boolean = false,
)

/**
 * 单个分类下文件列表的状态：浏览、搜索、重命名、删除与解包。
 */
@HiltViewModel
class FileViewerViewModel
    @Inject
    constructor(
        private val app: Application,
        private val repository: FileRepository,
    ) : AndroidViewModel(app) {
        private val _uiState = MutableStateFlow(FileViewerUiState())

        /**
         * 文件库的界面状态。
         */
        val uiState: StateFlow<FileViewerUiState> = _uiState.asStateFlow()

        // 内存管理：ViewModel 不持有 Bitmap。缩略图统一由 Coil 的缓存管理，ViewModel 只暴露
        // 文件实体，UI 通过 FileThumbnail 的 AsyncImage 按需加载，避免 Bitmap 被长期强引用而 OOM。
        // 半永久磁盘缩略图仍由 ThumbnailSyncManager 在后台补齐，配合 Coil 缓存保证滚动流畅。

        /**
         * 每个「分类 + 大小区间」只建一条列表流：重复调用（重组、返回页面）复用同一条，
         * 避免每次调用都新建 stateIn 并重复订阅数据库。
         *
         * key 必须带上区间：只按 category 做 key 时，从热力图「单个文件大小分布」点进某个
         * 大小档后，筛选结果会写进该分类的缓存，退回普通文件库看到的就是被过滤过的列表。
         */
        private val flattenedFlows = ConcurrentHashMap<FlowKey, StateFlow<List<FileListItem>?>>()

        /**
         * 列表流的缓存键：分类 + 大小区间（区间为 null 表示整个分类）。
         */
        private data class FlowKey(
            val category: String,
            val minSize: Long?,
            val maxSize: Long?,
        )

        /**
         * 取指定分类展开后的条目列表（日期表头 + 文件），并按当前搜索词过滤。
         *
         * @param category 目标分类
         * @param minSize 下界（含）。为 null 时不按大小过滤 —— 区间左闭右开，只有上界没有下界没有意义
         * @param maxSize 上界（不含）。null 表示无上限，对应最后一档「X 以上」
         */
        fun getFlattenedFiles(
            category: String,
            minSize: Long? = null,
            maxSize: Long? = null,
        ): StateFlow<List<FileListItem>?> {
            // 统一成「闭开区间」再进 key，避免 (min, null) 与 (min, MAX_VALUE) 建出两条内容相同的流
            val range = minSize?.let { min -> min to (maxSize ?: Long.MAX_VALUE) }
            return flattenedFlows.getOrPut(FlowKey(category, range?.first, range?.second)) {
                createFlattenedFlow(category, range)
            }
        }

        /**
         * 建一条分类列表流（每个分类只建一次，见 [getFlattenedFiles]）。
         *
         * 首帧不在调用线程（主线程）上同步跑 [buildFlattened]：「几万条实体 → 带日期表头的列表」
         * 这一步挪到后台线程（[warmFlow]），建好之前先发 null，界面据此显示加载态而不是「暂无资源」。
         *
         * 命中分类实体缓存时，预热结果先于数据库结果发出（主线程全程不参与），首屏几乎立即就绪；
         * 最终列表仍以数据库流为准。
         */
        private fun createFlattenedFlow(
            category: String,
            range: Pair<Long, Long>?,
        ): StateFlow<List<FileListItem>?> {
            // 区间文案只用于日志，方便排查「为什么这个列表这么短」
            val scope = range?.let { " [" + it.first + "≤size<" + it.second + ")" } ?: ""
            // 预热只把「建列表」挪到后台线程，数据来源不变（分类缓存 → 数据库）。
            // CategoryListCache 存的是整个分类的列表，拿它顶替筛选结果会先显示区间外的文件，
            // 因此只有不过滤时才走预热。
            val warmFlow =
                flow {
                    if (range == null) {
                        val entities = CategoryListCache.get(category)
                        if (entities != null) {
                            emit(withContext(Dispatchers.Default) { buildFlattened(category, entities) })
                        }
                    }
                }
            val source =
                if (range == null) {
                    repository.getFilesByCategory(category)
                } else {
                    repository.getFilesByCategoryAndSizeRange(category, range.first, range.second)
                }
            val liveFlow =
                source
                    // 导入与接管会在短时间内连续写库，合并成一次列表重建，避免几万条列表反复重建
                    .debounce(200)
                    // 只把整个分类的列表写回缓存：写回筛选结果会让下一次普通浏览拿到错数据
                    .onEach { if (range == null) CategoryListCache.put(category, it) }
                    .map { files -> withContext(Dispatchers.Default) { buildFlattened(category, files, scope) } }
                    .distinctUntilChanged()
                    .flowOn(Dispatchers.Default)
            val merged: Flow<List<FileListItem>?> =
                flow {
                    emitAll(warmFlow)
                    emitAll(liveFlow)
                }
            // initialValue = null 表示「还没查到」，界面据此显示加载态而不是「暂无资源」。
            // 订阅改为生命周期感知：Eagerly 会让页面不可见时几万行列表仍持续重建。
            return merged.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
        }

        /**
         * 按【天】分桶后再格式化日期。
         *
         * 对每条文件都跑一次 Date 与 SimpleDateFormat，几万条时单次就要上百毫秒；
         * 分桶后格式化次数从 O(文件数) 降到 O(天数)。
         */
        private fun buildFlattened(
            category: String,
            files: List<FileEntity>,
            scope: String = "",
        ): List<FileListItem> {
            val startedAt = System.currentTimeMillis()
            val result = mutableListOf<FileListItem>()
            var currentBucket = Long.MIN_VALUE
            // 本地时区，与表头 formatFileTime 保持同一日历日定义
            val calendar = Calendar.getInstance()
            files.forEach { entity ->
                val bucket = FileListItem.localDayBucket(calendar, entity.lastModified)
                if (bucket != currentBucket) {
                    currentBucket = bucket
                    result.add(FileListItem.Header(FileUtils.formatFileTime(entity.lastModified)))
                }
                result.add(FileListItem.FileItem(entity))
            }
            PjmLogger.d(
                "FileViewerViewModel",
                "构建列表: " + category + scope + " " + files.size + " 条 / " + (System.currentTimeMillis() - startedAt) + "ms",
            )
            return result
        }

        /**
         * 切换多选批处理模式。
         */
        fun setBatchMode(enabled: Boolean) {
            _uiState.update { it.copy(isBatchMode = enabled) }
        }

        /**
         * 重命名「库内显示名」。
         *
         * 只改数据库里的 name，磁盘文件名永远是 UUID —— 显示名与物理名彻底分开：
         * 用户可以按自己起的名字找文件，磁盘侧的命名规则也不会被打乱。
         */
        fun renameDisplayName(
            entity: FileEntity,
            newName: String,
        ) {
            val trimmed = newName.trim()
            if (trimmed.isBlank() || trimmed == entity.name) return
            viewModelScope.launch {
                runCatching { repository.updateDisplayName(entity.relativePath, trimmed) }
                    .onFailure { e ->
                        // 取消不是失败：吞掉 CancellationException 会破坏结构化并发
                        if (e is CancellationException) throw e
                        PjmLogger.e("FileViewerViewModel", "重命名失败", e)
                    }
            }
        }

        /**
         * 从资源柜删除单个文件。
         *
         * @param category 文件所属分类，删除后用于刷新对应列表
         * @param relativePath 相对 pjm_vault 的路径
         */
        suspend fun deleteFile(entity: FileEntity) =
            withContext(CabinetManager.PjmDispatchers.IO) {
                // 同一任务（删除）防连点；查重、扫描等不同任务可并行
                if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_DELETE)) {
                    withContext(
                        Dispatchers.Main,
                    ) { AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress)) }
                    return@withContext
                }
                try {
                    // 顶部横幅：删除进度（独立进度条）
                    CabinetManager.updateProgress(0.3f, app.getString(R.string.status_shredding), taskId = CabinetManager.TASK_DELETE)
                    val absolutePath = CabinetManager.getFileFromEntity(app, entity).absolutePath
                    app.imageLoader.diskCache?.remove(absolutePath)
                    ThumbnailCache.delete(app, entity)
                    repository.deleteFile(entity)
                    CabinetManager.updateProgress(1f, app.getString(R.string.status_delete_done), taskId = CabinetManager.TASK_DELETE)
                    delay(1000)
                    CabinetManager.clearProgress(CabinetManager.TASK_DELETE)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // viewModelScope 没有全局 CoroutineExceptionHandler：只靠 finally 时，
                    // 删除失败（文件被占用、权限异常）会直接闪退。
                    PjmLogger.e("FileViewerVM", "删除文件失败: ${e.javaClass.simpleName}", e as? Exception)
                } finally {
                    CabinetManager.endOperation(CabinetManager.TASK_DELETE)
                }
            }

        /**
         * 批量删除多个文件。
         *
         * @param category 文件所属分类，删除后用于刷新对应列表
         * @param relativePaths 待删除文件的相对路径
         */
        suspend fun deleteFiles(entities: List<FileEntity>) =
            withContext(CabinetManager.PjmDispatchers.IO) {
                if (entities.isEmpty()) return@withContext
                // 同一任务（删除）防连点，其他任务可并行
                if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_DELETE)) {
                    withContext(
                        Dispatchers.Main,
                    ) { AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress)) }
                    return@withContext
                }
                try {
                    // 顶部横幅：批量删除进度，使用独立进度条
                    CabinetManager.updateProgress(0.2f, app.getString(R.string.status_shredding), taskId = CabinetManager.TASK_DELETE)
                    val loader = app.imageLoader
                    val pathsToRemove = mutableSetOf<String>()
                    entities.forEach { entity ->
                        val absolutePath = CabinetManager.getFileFromEntity(app, entity).absolutePath
                        loader.diskCache?.remove(absolutePath)
                        loader.memoryCache?.remove(MemoryCache.Key(absolutePath))
                        ThumbnailCache.delete(app, entity)
                        pathsToRemove.add(entity.relativePath)
                    }
                    repository.deleteFiles(entities)
                    CabinetManager.updateProgress(1f, app.getString(R.string.status_delete_done), taskId = CabinetManager.TASK_DELETE)
                    delay(1000)
                    CabinetManager.clearProgress(CabinetManager.TASK_DELETE)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    PjmLogger.e("FileViewerVM", "批量删除失败: ${e.javaClass.simpleName}", e as? Exception)
                    // 必须让用户看到：调用方在启动删除前就清空选区并关掉弹窗，
                    // 只写日志时用户会以为「删除成功」，而列表其实一个没少。
                    withContext(Dispatchers.Main) {
                        val msg = app.getString(R.string.toast_batch_delete_failed)
                        AppNoticeBus.warning(title = msg)
                    }
                } finally {
                    CabinetManager.endOperation(CabinetManager.TASK_DELETE)
                }
            }

        /**
         * 把 .pjm 容器解开，内容放回普通分类。
         */
        fun extractPjmToCabinet(entity: FileEntity) {
            viewModelScope.launch {
                // 同一任务防连点，其他任务可并行
                if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_EXTRACT)) {
                    withContext(
                        Dispatchers.Main,
                    ) { AppNoticeBus.warning(title = app.getString(R.string.toast_operation_in_progress)) }
                    return@launch
                }
                try {
                    repository.extractPjmToCabinet(entity)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 解包失败（容器损坏、空间不足）不能变成闪退
                    PjmLogger.e("FileViewerVM", "提取容器失败: ${e.javaClass.simpleName}", e as? Exception)
                } finally {
                    CabinetManager.endOperation(CabinetManager.TASK_EXTRACT)
                }
            }
        }

        /**
         * 分类为空时触发一次数据库同步，找回磁盘上存在但索引里缺失的文件。
         */
        fun syncIfEmpty(category: String) {
            viewModelScope.launch(CabinetManager.PjmDispatchers.IO) {
                // 同一任务防连点，其他任务可并行
                if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_RECOVER)) return@launch
                try {
                    // 判空只需一次聚合查询，不必把该分类的实体全读进内存只看 size 是否为 0
                    val dbCount = repository.categoryCounts.first()[category] ?: 0
                    PjmLogger.d("FileViewerVM", "Checking category [$category], DB count: $dbCount")

                    if (dbCount == 0) {
                        val dir = CabinetManager.getCategoryDir(app, category)
                        val physicalFiles = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".thumbnail") }

                        PjmLogger.d("FileViewerVM", "Physical path: ${dir.absolutePath}, count: ${physicalFiles?.size ?: 0}")

                        if (!physicalFiles.isNullOrEmpty()) {
                            CabinetManager.updateProgress(
                                0f,
                                app.getString(R.string.status_recovering_assets),
                                taskId = CabinetManager.TASK_RECOVER,
                                isActive = true,
                            )
                            repository.syncDatabase()
                            CabinetManager.updateProgress(
                                1f,
                                app.getString(R.string.status_recovery_complete),
                                taskId = CabinetManager.TASK_RECOVER,
                                isActive = true,
                            )
                            delay(1000.milliseconds)
                            CabinetManager.clearProgress(CabinetManager.TASK_RECOVER)
                        } else {
                            // 如果当前分类文件夹为空，尝试扫描所有分类
                            PjmLogger.d("FileViewerVM", "Category folder empty, trying full sync check...")
                            // 判空改用 COUNT，不再把全库几万条实体读进内存
                            if (repository.totalFileCount() == 0L) {
                                val root = CabinetManager.getCategoryDir(app, CabinetManager.CAT_OTHERS).parentFile
                                val anyPhysical =
                                    root?.listFiles()?.any { it.isDirectory && (it.listFiles()?.isNotEmpty() == true) } == true
                                if (anyPhysical) {
                                    CabinetManager.updateProgress(
                                        0f,
                                        app.getString(R.string.status_recovering_files),
                                        taskId = CabinetManager.TASK_RECOVER,
                                        isActive = true,
                                    )
                                    repository.syncDatabase()
                                    CabinetManager.updateProgress(
                                        1f,
                                        app.getString(R.string.status_recovery_complete),
                                        taskId = CabinetManager.TASK_RECOVER,
                                        isActive = true,
                                    )
                                    delay(1000.milliseconds)
                                    CabinetManager.clearProgress(CabinetManager.TASK_RECOVER)
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 自动找回是进入空分类时触发的后台动作，失败时只能提示，不能闪退
                    PjmLogger.e("FileViewerVM", "自动找回失败: ${e.javaClass.simpleName}", e as? Exception)
                } finally {
                    CabinetManager.endOperation(CabinetManager.TASK_RECOVER)
                }
            }
        }
    }
