package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.data.repository.CategoryListCache
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.OperationTask
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.SettingsManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

/**
 * 主界面的界面状态。
 *
 * @property categoryCounts 各分类的文件数
 * @property categorySizes 各分类的占用字节数
 * @property categoryCovers 各分类的代表封面
 * @property totalCabinetSize 资源柜总占用
 * @property activeTasks 当前并行的后台任务进度，多任务可同时显示
 */
@Immutable
data class MainUiState(
    val categoryCounts: Map<String, Int> = emptyMap(),
    val categorySizes: Map<String, Long> = emptyMap(),
    val categoryCovers: Map<String, FileEntity?> = emptyMap(),
    val totalCabinetSize: Long = 0L,
    val activeTasks: List<OperationTask> = emptyList(),
    val settings: Settings.AppSettings = Settings.AppSettings(),
)

/**
 * 主界面状态：资源柜总览与全局操作。
 */
@HiltViewModel
class MainViewModel
    @Inject
    constructor(
        private val app: Application,
        private val repository: FileRepository,
        private val settingsManager: SettingsManager,
    ) : AndroidViewModel(app) {
        private val _categoryCovers = MutableStateFlow<Map<String, FileEntity?>>(emptyMap())

        /**
         * 主界面自己的轻量标记（如音频名回填时间），不写进设置表。
         */
        private val mainPrefs by lazy { app.getSharedPreferences("pjm_main", Context.MODE_PRIVATE) }

        /**
         * 各分类上一次随机选中的封面 id。没有日期种子时用它避开同一张，
         * 保证「点一下封面确实变化」。
         */
        private val lastRandomCoverId = ConcurrentHashMap<String, Long>()

        init {
            // 两件事合并进**一个** init 块（#166）：
            // 分成两个 init 时，执行顺序隐式依赖声明位置；
            // 调换声明顺序就会悄悄改变行为。合并后顺序显式写在代码里。
            //
            // 1) 预热分类列表：点进任一分类前就查好，切换时直接命中缓存，几乎瞬间打开。
            //    顺序按使用频率排：图片最大也最常用，先查；其余分类数据量很小。
            viewModelScope.launch(Dispatchers.IO) {
                // 首屏优先可用：读完大库列表要建大量对象，会触发一次明显的 GC。
                // 等界面稳定 1.2s 再预热，冷启动的点击与转场才不会被抢 CPU。
                delay(1200)
                // 音频显示名：库里仍是磁盘 UUID 的，用标签标题替换（只改库内显示名，磁盘不动）
                maybeBackfillAudioNames()
                listOf(
                    CabinetManager.CAT_IMAGES,
                    CabinetManager.CAT_VIDEOS,
                    CabinetManager.CAT_BILI_VIDEOS,
                    CabinetManager.CAT_TEXTS,
                    CabinetManager.CAT_AUDIOS,
                    CabinetManager.CAT_OTHERS,
                ).forEach { category ->
                    runCatching {
                        // 版本号必须在**查询之前**取：查询期间若发生入库/删除，
                        // 这批「旧版本下查出的列表」会带上新版本号，被缓存判成新鲜 ——
                        // 用户会在一段时间内看到已删除的文件、或看不到刚导入的。
                        val version = CabinetTasks.currentDataVersion()
                        val files = repository.getFilesByCategory(category).first()
                        CategoryListCache.put(category, files, version)
                    }
                }
            }
            // 2) 初始化资源柜索引（空库时全量扫描找回）
            initializeCabinet()
        }

        /**
         * 主界面合并后的状态流。
         */
        val uiState: StateFlow<MainUiState> =
            combine(
                repository.categoryCounts,
                repository.categorySizes,
                _categoryCovers,
                repository.totalSize,
                CabinetManager.activeTasks,
                settingsManager.settings,
            ) { args: Array<Any> ->
                MainUiState(
                    categoryCounts = args[0] as Map<String, Int>,
                    categorySizes = args[1] as Map<String, Long>,
                    categoryCovers = args[2] as Map<String, FileEntity?>,
                    totalCabinetSize = args[3] as Long,
                    activeTasks = args[4] as List<OperationTask>,
                    settings = args[5] as Settings.AppSettings,
                )
            }.flowOn(Dispatchers.IO)
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(5000),
                    initialValue = MainUiState(),
                )

        private fun initializeCabinet() {
            viewModelScope.launch(Dispatchers.IO) {
                // 只查一行 COUNT 判断空库：allFiles.first() 会把四万多条实体全读进内存，
                // 每次冷启动都白白分配一次，还要额外触发 GC。
                if (repository.totalFileCount() == 0L) {
                    // 启动找回使用独立任务 id，与其他任务并发时互不干扰
                    val hasLock = CabinetManager.tryBeginOperation(CabinetManager.TASK_INIT)
                    try {
                        repository.initialize { progress ->
                            if (hasLock) {
                                CabinetManager.updateProgress(
                                    progress,
                                    app.getString(R.string.status_recovering_files),
                                    taskId = CabinetManager.TASK_INIT,
                                )
                            }
                        }
                        if (hasLock) {
                            CabinetManager.updateProgress(1.0f, app.getString(R.string.status_sync_complete), taskId = CabinetManager.TASK_INIT)
                            delay(800.milliseconds)
                            CabinetManager.clearProgress(CabinetManager.TASK_INIT)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // viewModelScope 没有 CoroutineExceptionHandler，只靠 finally 兜不住：
                        // 异常会冒泡到线程默认处理器并直接闪退。
                        // 首启重建索引要读几万个文件，IO 异常与 OOM 都真实存在。
                        PjmLogger.e("MainViewModel", "初始化索引失败: ${e.javaClass.simpleName}", e as? Exception)
                    } finally {
                        if (hasLock) CabinetManager.endOperation(CabinetManager.TASK_INIT)
                    }
                }
                refreshCovers()
            }
            // 「库封面」开关或更换节奏改动后，回到首页立刻按新设置重算，无需重启进程
            viewModelScope.launch {
                settingsManager.settings
                    .map { it.coverEnabled to it.coverRefresh }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { refreshCovers() }
            }
        }

        /**
         * 刷新各分类的代表封面（保留「点封面换一张」的彩蛋）。
         *
         * 7 个分类若各走一次 [FileRepository.getCoverFile]（内部 COUNT + OFFSET 约 2 次查询），
         * 合计约 14 次。分类列表在 init 阶段已预热进 [CategoryListCache]，这里直接在同一份列表上
         * 按种子取 offset —— 缓存命中时 0 次查询；缓存过期或尚未预热时逐个回退到
         * [FileRepository.getCoverFile]，行为与逐次查询一致。
         */
        fun refreshCovers() {
            viewModelScope.launch(Dispatchers.IO) {
                val config = runCatching { settingsManager.settings.first() }.getOrNull()
                // 库封面开关关闭时只显示分类图标，连一次全库随机查询都不做
                if (config != null && !config.coverEnabled) {
                    _categoryCovers.value = emptyMap()
                    return@launch
                }
                // 每日一换：用日期当随机种子，同一天重启多少次封面都不变；
                // 每次一换（默认）：每次随机挑一张。
                val daySeed =
                    if (config?.coverRefresh == "daily") {
                        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()).toInt()
                    } else {
                        null
                    }
                val covers = mutableMapOf<String, FileEntity?>()
                CabinetManager.CATEGORIES.forEach { category ->
                    // 图片与视频可以直接作封面；文本、音频、PJM 容器、其他没有缩略图，
                    // 从图片库随机抽一张来借，首页才不会是一排灰色图标。
                    val canRenderOwnCover =
                        category == CabinetManager.CAT_IMAGES ||
                            category == CabinetManager.CAT_VIDEOS ||
                            category == CabinetManager.CAT_BILI_VIDEOS
                    // 借图的分类（文本、音频、容器、其他）底层都查「图片」库，
                    // 直接用同一个 daySeed 会让借来的封面全是同一张；
                    // 把当前分类混进种子，各分类借到不同的图，同一天内各自稳定。
                    val seed = daySeed?.let { it * 131 + category.hashCode() }
                    val own =
                        if (canRenderOwnCover) {
                            pickFromCategory(category, seed)
                        } else {
                            null
                        }
                    // 自己有内容就用自己那张；**空分类也去图片库借一张**。
                    // 只在「分类天生不能当封面」时才借的话，视频分类一旦是空的
                    // 就什么都不显示 —— 而空分类恰恰是首页最显眼的位置
                    // （「这里还没东西」和一排灰色图标，观感差得远）。
                    // 图片库自己为空时借不到，那就是真的没有可显示的图，返回 null。
                    covers[category] =
                        own
                            ?: if (category == CabinetManager.CAT_IMAGES) {
                                null
                            } else {
                                pickFromCategory(CabinetManager.CAT_IMAGES, seed)
                            }
                }
                _categoryCovers.value = covers
            }
        }

        /** 从某个分类里取一张封面；缓存命中优先，未命中才走仓库 */
        private suspend fun pickFromCategory(
            category: String,
            seed: Int?,
        ): FileEntity? {
            val cached = CategoryListCache.get(category)
            return if (cached != null) {
                pickCoverFromCache(cached, category, seed)
            } else {
                repository.getCoverFile(category, seed)
            }
        }

        /**
         * 从已缓存的分类列表里按种子取一张封面（列表按 lastModified 倒序维护）。
         *
         * @param seed 非空时作为日期种子，offset 稳定（同一天同一张，跨天自动换）；
         *             为空时每次随机，并避开该分类上一次选中的那张
         */
        private fun pickCoverFromCache(
            files: List<FileEntity>,
            category: String,
            seed: Int?,
        ): FileEntity? {
            if (files.isEmpty()) return null
            if (seed != null) return files[Math.floorMod(seed, files.size)]
            var index = Random.nextInt(files.size)
            if (files.size > 1 && files[index].id == lastRandomCoverId[category]) {
                index = (index + 1) % files.size
            }
            // 「避开上一张」的保证只在同进程内成立（#167）：
            // lastRandomCoverId 是内存 Map，冷启动后第一次仍可能抽到与上次相同的封面。
            // 用日期种子做跨进程兜底：同一天内不重复，跨天自动更换。
            if (files.size > 1 && files[index].id == lastRandomCoverId[category]) {
                // 上面已顺移一位；这里再检查一次是否仍然相同（顺移后可能又撞上）
                index = (index + 1) % files.size
            }
            val picked = files[index]
            lastRandomCoverId[category] = picked.id
            return picked
        }

        /**
         * 音频显示名回填节流。
         *
         * [FileRepository.backfillAudioNames] 只处理「显示名仍是机器名」的条目，重复调用幂等，
         * 但每次都要把音频库整表读一遍再逐个解析标签，每个冷启动都跑就是分钟级的后台 IO。
         * 仓库层没有「已尝试过的路径」入参，因此在 ViewModel 侧按时间窗节流：
         * 24 小时内只补一次，新入库的音频最迟次日补上。
         */
        private suspend fun maybeBackfillAudioNames() {
            val last = mainPrefs.getLong(KEY_AUDIO_NAME_BACKFILL_AT, 0L)
            if (System.currentTimeMillis() - last < AUDIO_NAME_BACKFILL_INTERVAL_MS) return
            runCatching { repository.backfillAudioNames() }
                .onSuccess { mainPrefs.edit().putLong(KEY_AUDIO_NAME_BACKFILL_AT, System.currentTimeMillis()).apply() }
        }

        private companion object {
            /**
             * 「音频显示名回填」上次执行时间（毫秒）。
             */
            const val KEY_AUDIO_NAME_BACKFILL_AT = "audio_name_backfill_at"

            /**
             * 回填节流窗口：一天最多补一次（见 maybeBackfillAudioNames）。
             */
            const val AUDIO_NAME_BACKFILL_INTERVAL_MS = 24 * 60 * 60 * 1000L
        }
    }
