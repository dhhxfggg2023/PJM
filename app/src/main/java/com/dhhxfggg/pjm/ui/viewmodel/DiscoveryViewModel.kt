package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import android.media.MediaMetadataRetriever
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.ViewHistoryDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.ViewHistoryEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.SettingsManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/** 裁剪后保留在「当前页」之前的条数：用户仍能往回翻这么多页。 */
private const val WINDOW_KEEP_BEHIND = 100

/** 「当前页 - 窗口起点」超过这个条数才裁一次（不是每翻一页都搬运列表）。 */
private const val WINDOW_TRIM_ABOVE = 300

/**
 * 窗口起点之前保留的历史条数。向左加载时从这里取，避免把整个会话看过的页都留在内存。
 */
private const val WINDOW_KEEP_HISTORY = 100

/**
 * 发现页浏览队列的「窗口」：[baseIndex] 是窗口起点对应的**全局页序号**，[items] 是窗口内条目。
 *
 * 队列原本只增不减，长会话里内存随观看向后无限增长。裁剪只从**队头**丢弃不可见页：
 * 页序号保持全局（Pager 的 page = [baseIndex] + 窗口内下标），所以裁头只让 [baseIndex] 变大，
 * 当前页及其附近的页号与内容都不变 —— 不会出现可见内容跳变。
 *
 * [baseIndex] 与 [items] 必须放在同一份状态里：拆成两个 Flow 时中间会有一次
 * 「新列表 + 老起点」的发射，那一帧按错位下标取内容，正是要避免的跳变。
 */
@Immutable
data class DiscoveryWindow(
    val baseIndex: Int = 0,
    val items: List<DiscoveryItem> = emptyList(),
) {
    /** Pager 总页数：包含已被裁掉的头部，所以裁剪不会改变当前页的位置。 */
    val pageCount: Int get() = baseIndex + items.size

    /** 全局页序号 → 窗口内条目；落在窗口之外（历史已裁剪/尚未加载）时返回 null，由调用方显示占位。 */
    fun itemAt(globalIndex: Int): DiscoveryItem? = items.getOrNull(globalIndex - baseIndex)

    /** 窗口起点之前是否还有可加载的历史页。 */
    val canLoadEarlier: Boolean get() = baseIndex > 0
}

/**
 * 向左扩展窗口：把起点前移 [count] 条，[items] 由调用方同步补上对应历史条目。
 * 纯函数，便于单测直接断言。
 */
fun expandWindowBackward(
    current: DiscoveryWindow,
    count: Int,
    history: List<DiscoveryItem>,
): DiscoveryWindow {
    if (count <= 0 || history.isEmpty() || current.baseIndex <= 0) return current
    val take = minOf(count, current.baseIndex, history.size)
    return DiscoveryWindow(
        baseIndex = current.baseIndex - take,
        items = history.takeLast(take) + current.items,
    )
}

/**
 * 计算窗口裁剪后的队头起点（全局页序号）。纯函数，便于单测直接断言。
 *
 * 规则：当前页相对窗口起点超过 [WINDOW_TRIM_ABOVE] 条时裁一次，裁掉「相对页号 - keep」条，
 * 让当前页前方恰好保留 [keep] 条。
 *
 * @param total 窗口内条目总数
 * @param settled 当前停稳页的全局页序号
 * @param base 当前窗口起点对应的全局页序号
 * @param keep 裁剪后要保留在当前页之前的条数
 * @return 裁剪后的窗口起点；不需要裁剪时原样返回 [base]
 */
fun computeWindow(
    total: Int,
    settled: Int,
    base: Int,
    keep: Int = WINDOW_KEEP_BEHIND,
): Int {
    if (total <= 0 || keep < 0) return base
    val lastIndex = base + total - 1
    // 页号越界（正在切换分类/列表刚被清空）时按最近的合法页算，绝不返回非法起点
    val relative = settled.coerceIn(base, lastIndex) - base
    if (relative <= WINDOW_TRIM_ABOVE) return base
    val drop = relative - keep
    return if (drop <= 0) base else base + drop
}

/**
 * 发现页的 ViewModel：按全量打乱队列推送随机条目。
 *
 * 队列语义（详见 [DiscoveryQueue]）：
 * · 一轮内绝不重复：送出的路径会记入浏览历史，不会再次入选；
 * · 一轮 = 分类内每条都看过一遍；全部看过才清空历史并重新洗牌，即「看完自动重来」；
 * · 进度跨启动延续：判定只看浏览历史里有没有记录，库再大也能分多次接着看。
 *
 * 这里刻意不保存任何进程内的轮次状态：ViewModel 随导航条目销毁重建，内存状态会丢，
 * 而「看过没有」必须持久，只留一个来源才不会出现两者不一致。
 */
@HiltViewModel
class DiscoveryViewModel
    @Inject
    constructor(
        private val application: Application,
        private val fileDao: FileDao,
        private val viewHistoryDao: ViewHistoryDao,
        private val repository: FileRepository,
        private val settingsManager: SettingsManager,
    ) : AndroidViewModel(application) {
        private val _window = MutableStateFlow(DiscoveryWindow())

        /**
         * 被裁剪掉的历史条目，按全局页序号缓存，供向左回看时重新装入窗口。
         * 只保留最近一段（[WINDOW_KEEP_HISTORY] 条），避免整个会话的条目常驻内存。
         */
        private val droppedHistory = ArrayDeque<DiscoveryItem>()
        private val _discoveryMode = MutableStateFlow(DiscoveryMode.BILI_VIDEOS)
        private val _isLoading = MutableStateFlow(value = false)
        private val _audioCover = MutableStateFlow<String?>(null)

        /**
         * 发现页合并后的界面状态。
         */
        val uiState: StateFlow<DiscoveryUiState> =
            combine(
                _window,
                _discoveryMode,
                _isLoading,
                _audioCover,
            ) { window, mode, loading, audioCover ->
                DiscoveryUiState(window.items, mode, loading, audioCover)
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = DiscoveryUiState(),
            )

        /**
         * 浏览队列窗口（全局页起点 + 裁剪后的条目）。
         *
         * 界面的页数、取页内容与标记浏览都只读这一份：起点与列表来自同一次发射，
         * 不会出现「新列表配老起点」的错位一帧。
         */
        val window: StateFlow<DiscoveryWindow> = _window.asStateFlow()

        // 分类由调用方在取批之初固化后显式传入，DAO 回调绝不读 _discoveryMode ——
        // 否则切分类时在途的旧批次会作用到新分类（详见 DiscoveryQueue 类注释）。
        private val queue =
            DiscoveryQueue(
                // 只按批取未看路径（#17）：一次把整分类的未看路径读进内存，
                // 而实际每次只消费几十条。分页上限 500 条/批，
                // 一次也只读几百条 String 而不是几万条。
                // 游标按 files.id 往后走（键集分页，不是 OFFSET）：
                // OFFSET 记的是「当前未看集合里的位置」，用户每看一张集合就变一次，
                // 位置跟着漂移，会整段跳过没看过的行；键集游标与集合无关，一轮里每行走一次（#D1）。
                unviewedPage = { category, afterId ->
                    val rows = viewHistoryDao.getUnviewedPathsByCategoryPaged(category, afterId, UNVIEWED_PAGE_LIMIT)
                    UnviewedPage(
                        paths = rows.map { it.relativePath },
                        cursor = rows.lastOrNull()?.id ?: afterId,
                    )
                },
                // 一轮是否走完看的是「还没看过的条数」，不是「某一页是不是空的」：
                // 没看过的超过一页时，被 LIMIT 截断的那一页永远不为空，
                // 用它判定会让大分类永远走不完一轮（#D1）。
                unviewedCount = { category -> viewHistoryDao.getUnviewedCountByCategory(category) },
                // 只要判断「分类是不是空的」：用 COUNT 聚合，不要把整分类的路径全读进内存
                hasAnyPaths = { category -> fileDao.getCountByCategory(category) > 0 },
                // 整轮看完后清掉本分类的浏览记录，下一轮又是全新一遍
                onRoundRestart = { category -> viewHistoryDao.clearByCategory(category) },
            )

        private val idGenerator = AtomicLong(0)

        /** 批次代际：切分类/重新加载会作废在途批次，避免旧分类结果混入新列表 */
        private var loadGeneration = 0

        /*
         * 本轮里「不可用」的路径黑名单（转给队列，队列在补队时排除它们）。
         *
         * 不可播放的文件（磁盘上已不存在 / 时长无效 / 0 字节）在队列的
         * [DiscoveryQueue.nextBatch] 里就已被记为 served，却永远不会写进浏览历史 ——
         * 于是「没看过的条数」降不下来，队列一空就要走「补看」那条路，
         * 补完还是播不了，只能重开一轮。
         * 表现是「发现页刷不出东西」，后台是反复查询（#154）。
         *
         * 这些文件在库里永远不会变成可播放，正确做法是把它们排除在「本轮待看」之外。
         */

        /** 合并连续删除触发的浏览历史孤儿清理（见 [schedulePurgeOrphans]） */
        private var purgeJob: Job? = null

        init {
            viewModelScope.launch {
                // 先用设置里的默认分类确定模式，再建队列/取内容：
                // 否则会先按 B站 建队列并加载一批，界面先闪一下 B站 才切到用户设的分类。
                val defaultMode =
                    runCatching { settingsManager.settings.first().discoveryDefaultMode }
                        .getOrDefault("bili_videos")
                        .toDiscoveryMode()
                if (defaultMode != _discoveryMode.value) _discoveryMode.value = defaultMode

                // 播种「本次会话交出过什么」：离开该页再回来重建后，已看过的不该再被推一遍。
                runCatching { viewHistoryDao.getViewedPathsByCategory(_discoveryMode.value.value) }
                    .onSuccess { queue.seedServed(it) }
                    .onFailure { PjmLogger.e("DiscoveryViewModel", "恢复浏览记录失败", it) }
                loadMoreItems()

                // 底部 Tab 用 saveState/restoreState 导航，发现页的 ViewModel 不会重建，
                // 只读一次设置不够：用户改了默认分类，这个实例仍在，页面会永远停在老分类上。
                // 因此持续监听「默认分类」这一个字段，变了就切过去；drop(1) 丢掉已经用过的当前值，
                // 其它设置的变化不会打断正在看的内容。
                settingsManager.settings
                    .map { it.discoveryDefaultMode }
                    .drop(1)
                    .distinctUntilChanged()
                    .collect { name ->
                        val mode = name.toDiscoveryMode()
                        if (mode != _discoveryMode.value) setMode(mode)
                    }
            }
        }

        /**
         * 每次进入发现页都重新应用一次「默认分类」。
         *
         * 若只在初始化时读一次，用户手动切到别的分类、离开再回来，页面会停在手动切过去的
         * 那个分类上，看起来就是「默认分类只生效一次」。
         */
        fun applyDefaultMode() {
            viewModelScope.launch {
                val mode =
                    runCatching { settingsManager.settings.first().discoveryDefaultMode }
                        .getOrDefault("bili_videos")
                        .toDiscoveryMode()
                if (mode != _discoveryMode.value) setMode(mode)
            }
        }

        private fun String.toDiscoveryMode(): DiscoveryMode =
            when (this) {
                "images" -> DiscoveryMode.IMAGES
                "videos" -> DiscoveryMode.VIDEOS
                "audios" -> DiscoveryMode.AUDIOS
                else -> DiscoveryMode.BILI_VIDEOS
            }

        /**
         * 记录「这一张真的被看了」。
         *
         * 必须逐张调用，且只在条目真正上屏（分页器停稳）时调用：若改成「取批即写入浏览历史」，
         * 用户翻到第 1 张就退出时，一批 10 张都会被记为看过，剩下 9 张再也不出现。
         *
         * @param relativePath 真正展示过的条目路径
         */
        fun markViewed(relativePath: String) {
            if (relativePath.isBlank()) return
            queue.markServed(relativePath)
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    viewHistoryDao.markViewed(
                        ViewHistoryEntity(relativePath, System.currentTimeMillis()),
                    )
                }.onFailure { PjmLogger.e("DiscoveryViewModel", "写入浏览记录失败", it) }
            }
        }

        /**
         * 页面停稳：回传全局页序号，并在「不在播放」时裁剪浏览队列的队头。
         *
         * 长会话里队列只增不减，内存随观看向后增长；这里只在当前页前方积压超过
         * [WINDOW_TRIM_ABOVE] 条时裁一次，保留 [WINDOW_KEEP_BEHIND] 条回头余量。
         * 裁剪只抬 [DiscoveryWindow.baseIndex]，页号保持全局，所以可见页内容不跳变；
         * 也完全不碰 [DiscoveryQueue] 的 served 判定（那只看浏览历史，不看 UI 列表）。
         *
         * @param globalIndex 停稳页的全局页序号
         * @param canTrim 当前没有页在播放/缓冲时才为 true（由 Screen 判定并传入）：
         *   播放中不动列表，避免重建页面、打断正在用的解码器；播放一停 Screen 会用同一个
         *   页序号再回调一次，裁剪那时补上。
         */
        fun onPageSettled(
            globalIndex: Int,
            canTrim: Boolean,
        ) {
            if (globalIndex < 0 || !canTrim) return
            // 读 → 算 → 写必须**原子**完成。deleteFile（IO 线程）与 onPageSettled（主线程）
            // 确实会同时写同一份 _window：非原子的「读旧值 → 算 → 写回」会丢更新 ——
            // 删除落在读与写之间时，写回的是删除前的快照，已删条目就「复活」了。
            //
            // update {} 会因 CAS 重试而多次执行 lambda，所以里面**只写局部变量**；
            // 历史队列的增删放在更新成功之后，重试不会导致重复入队（#140）。
            var trimmed: List<DiscoveryItem> = emptyList()
            _window.update { current ->
                val newBase = computeWindow(current.items.size, globalIndex, current.baseIndex, WINDOW_KEEP_BEHIND)
                val dropped = newBase - current.baseIndex
                if (dropped <= 0) {
                    trimmed = emptyList()
                    current
                } else {
                    // 把裁掉的页留作历史，向左回看时可原样装回（同一个 displayId，播放器状态不重建）
                    trimmed = current.items.take(dropped)
                    current.copy(baseIndex = newBase, items = current.items.drop(dropped))
                }
            }
            if (trimmed.isEmpty()) return
            // 历史队列的增删放在窗口写回之后：即便这里被打断，最坏也只是历史多几条或少几条，
            // 不会把窗口本身改坏（窗口的 state 才是页面对齐的依据）。
            synchronized(droppedHistory) {
                trimmed.forEach { droppedHistory.addLast(it) }
                while (droppedHistory.size > WINDOW_KEEP_HISTORY) droppedHistory.removeFirst()
            }
        }

        /**
         * 向左回看：把缓存的历史条目装回窗口起点之前。
         * 历史按全局页序号连续保存；不足 [count] 条时只装回已有的部分。
         */
        fun loadEarlier(count: Int = WINDOW_KEEP_HISTORY) {
            if (count <= 0) return
            // 与 onPageSettled 同样把副作用移出 update {}（#140）：
            // 历史队列的取出不能在 CAS 重试里做，否则重试会多取或少取。
            val restored =
                synchronized(droppedHistory) {
                    if (droppedHistory.isEmpty()) return
                    val current = _window.value
                    val take = minOf(count, current.baseIndex, droppedHistory.size)
                    if (take <= 0) return
                    val items = droppedHistory.takeLast(take)
                    repeat(take) { droppedHistory.removeLast() }
                    items
                }
            val current = _window.value
            val next = expandWindowBackward(current, restored.size, restored)
            if (next !== current) _window.value = next
        }

        /**
         * 切换发现模式（例如从图片切到视频）。
         *
         * @param mode 新的发现模式
         */
        fun setMode(mode: DiscoveryMode) {
            if (_discoveryMode.value == mode) return
            _discoveryMode.value = mode
            // 换分类 = 换一份列表：窗口起点必须一起归零，否则页号会指到不存在的条目
            _window.value = DiscoveryWindow()
            droppedHistory.clear()
            // 黑名单按分类有效：换分类后旧分类的坏文件名单不再适用
            queue.clearUnusable()
            viewModelScope.launch {
                // 只丢弃已排队的部分；浏览历史与分类无关，故意保留，
                // 免得切回来时把刚看过的内容重播一遍。
                queue.dropPending()
                // 作废在途批次：否则旧分类的结果会在切换后追加进新列表
                loadGeneration++
                _isLoading.value = false
                loadMoreItems()
            }
        }

        /**
         * 取下一批条目。
         *
         * 队列只产出「还没看过」的路径；取不到内容且本轮确实走完时，才清空本分类历史
         * 重开一轮（看完自动重来）。重开必须在拿到空批次之后显式做，
         * 否则同一批会跨越轮次边界，轮次就无法归属。
         */
        private suspend fun takeBatch(
            limit: Int,
            category: String,
        ): List<FileEntity> {
            var paths = queue.nextBatch(limit, category)
            if (paths.isEmpty()) {
                // 先判本轮是否真的走完（只有走完了才允许清历史重开）。
                // 判定用的是 COUNT（不是某一页），所以大分类也能判定出「走完了」（#D1）。
                if (queue.isRoundComplete(category)) {
                    if (queue.restartNextRound(category)) {
                        paths = queue.nextBatch(limit, category)
                    }
                } else {
                    // 快速划过的页被标记 served 却从未上屏：只放掉「本次会话送出过、
                    // 但数据库里仍记为没看过」的那些，让它们再上屏一次（#D1）。
                    // 整批放行会把用户刚看过的内容复活成重复推送，所以只放这一部分。
                    if (queue.releaseUnviewed(category) > 0) {
                        paths = queue.nextBatch(limit, category)
                    }
                    if (paths.isEmpty()) {
                        // 本轮没有可补的内容了（用户一直快速划过）：重新洗牌再来一轮，
                        // 而不是让发现页空着 —— 空白页会被当成「应用坏了」。
                        // 这一轮看过的内容下一轮还会出现（轮次本身就是「看一遍再来一遍」）。
                        if (queue.restartNextRound(category)) {
                            paths = queue.nextBatch(limit, category)
                        }
                    }
                }
            }
            if (paths.isEmpty()) return emptyList()
            return fileDao.getFilesByPaths(paths)
        }

        /**
         * 从打乱队列里顺序取 limit 个条目，保证一轮内不重复、且全部会轮到。
         */
        fun loadMoreItems() {
            if (_isLoading.value) return
            val generation = ++loadGeneration
            val mode = _discoveryMode.value
            _isLoading.value = true
            viewModelScope.launch {
                try {
                    // 音频默认封面：从图片库随机抽一张（#147）。
                    // 不能只在首次取批时抽一次：被抽中的那张图之后被删除，
                    // 音频页就会一直显示加载失败的封面。
                    // 每次进音频模式都重抽 —— 抽到的文件若已不存在就再抽一次。
                    if (mode == DiscoveryMode.AUDIOS) {
                        val cover =
                            withContext(Dispatchers.IO) {
                                repository.getRandomFileByCategory(CabinetManager.CAT_IMAGES)?.relativePath
                            }
                        val current = _audioCover.value
                        val stillThere =
                            current != null &&
                                withContext(Dispatchers.IO) {
                                    java.io.File(CabinetPaths.cabinetRoot(getApplication()), current).exists()
                                }
                        if (!stillThere) _audioCover.value = cover
                    }
                    val entities: List<FileEntity> = withContext(Dispatchers.IO) { takeBatch(10, mode.value) }
                    // 切分类后旧批次直接丢弃，绝不追加进新模式的列表
                    if (generation != loadGeneration || _discoveryMode.value != mode) return@launch
                    if (entities.isEmpty()) return@launch

                    // 本批里被判为「不可用」的路径（磁盘上已删 / 时长无效 / 0 字节）：
                    // 它们已被队列记为 served 却永远不会写浏览历史，
                    // 不记黑名单就会一轮轮被重新抽出来、重新过滤（#154）。
                    val badPaths = mutableListOf<String>()
                    val newBatch: List<DiscoveryItem> =
                        withContext(Dispatchers.IO) {
                            entities.mapNotNull { entity ->
                                val file = CabinetManager.getFileFromEntity(application, entity)
                                if (!file.exists()) {
                                    badPaths.add(entity.relativePath)
                                    return@mapNotNull null
                                }
                                val isVideo = entity.category == CabinetManager.CAT_BILI_VIDEOS || entity.category == CabinetManager.CAT_VIDEOS
                                if (isVideo && !hasValidVideoDuration(file)) {
                                    badPaths.add(entity.relativePath)
                                    return@mapNotNull null
                                }
                                if (entity.category == CabinetManager.CAT_AUDIOS && file.length() <= 0L) {
                                    badPaths.add(entity.relativePath)
                                    return@mapNotNull null
                                }
                                val id = idGenerator.incrementAndGet()
                                when (entity.category) {
                                    CabinetManager.CAT_IMAGES -> DiscoveryItem.Image(id, file, entity)
                                    CabinetManager.CAT_AUDIOS -> DiscoveryItem.Audio(id, file, entity)
                                    else -> DiscoveryItem.Video(id, file, entity)
                                }
                            }
                        }
                    // 坏文件登记进队列的黑名单：补队时直接排除，不会再被抽出来（#154）
                    if (badPaths.isNotEmpty()) queue.markUnusable(badPaths)
                    // 本批全部落空（全是坏文件）时，把它们从「已送出」占位里放掉，
                    // 否则队列会认为这一轮已经把它们送完了，却又永远等不到浏览历史，
                    // 本轮无法收尾（#154）。
                    if (newBatch.isEmpty() && badPaths.isNotEmpty()) {
                        queue.forgetServed(badPaths)
                    }

                    _window.update { it.copy(items = it.items + newBatch) }
                } catch (e: CancellationException) {
                    // 划走页面/离开发现页时不能把它记成「加载失败」继续写幽灵状态
                    throw e
                } catch (e: Exception) {
                    PjmLogger.e("DiscoveryViewModel", "Load items failed", e)
                } finally {
                    if (generation == loadGeneration) _isLoading.value = false
                }
            }
        }

        /**
         * 校验视频是否可正常播放（时长 > 0 且元数据可解析）。
         * 损坏文件、0 字节文件、未完成下载的视频都会被过滤。
         */
        private fun hasValidVideoDuration(file: File): Boolean {
            if (file.length() <= 0) return false
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(file.absolutePath)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                duration > 0
            } catch (_: Exception) {
                false
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
            }
        }

        /**
         * 删除文件，并从发现列表里移除。
         *
         * @param entity 待删除的文件实体
         */
        fun deleteFile(entity: FileEntity) {
            viewModelScope.launch(Dispatchers.IO) {
                // 同一任务（删除）防连点；查重、扫描等可并行
                if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_DELETE)) {
                    withContext(Dispatchers.Main) {
                        AppNoticeBus.warning(title = application.getString(R.string.toast_operation_in_progress))
                    }
                    return@launch
                }
                try {
                    // 顶部横幅：删除进度提示（独立进度条，与其他任务并行显示）
                    CabinetManager.updateProgress(0.3f, application.getString(R.string.status_shredding), taskId = CabinetManager.TASK_DELETE)
                    CabinetManager.deleteFile(application, entity.relativePath, fileDao)
                    _window.update { current ->
                        val remaining = current.items.filter { it.entity.relativePath != entity.relativePath }
                        // 删空了就回到初始窗口，别让 baseIndex 停在一个空列表上
                        if (remaining.isEmpty()) DiscoveryWindow() else current.copy(items = remaining)
                    }
                    // 历史记录随之清理，避免「已看过」里残留已删除的路径。
                    // purgeOrphans 是两表全扫：连续删多个文件时合并成一次延时清理（见 schedulePurgeOrphans）
                    schedulePurgeOrphans()
                    CabinetManager.updateProgress(1f, application.getString(R.string.status_delete_done), taskId = CabinetManager.TASK_DELETE)
                    delay(1000)
                    CabinetManager.clearProgress(CabinetManager.TASK_DELETE)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    PjmLogger.e("DiscoveryVM", "删除文件失败: ${e.javaClass.simpleName}", e as? Exception)
                    // 只写日志不够：失败时进度横幅停在「正在粉碎」不动，
                    // 文件还在列表里 —— 用户看到的是一个永远不结束的操作，
                    // 会反复点删除（每次都失败）。这里清掉横幅并明确说失败。
                    CabinetManager.clearProgress(CabinetManager.TASK_DELETE)
                    withContext(Dispatchers.Main) {
                        AppNoticeBus.warning(title = application.getString(R.string.toast_delete_failed, 1))
                    }
                } finally {
                    CabinetManager.endOperation(CabinetManager.TASK_DELETE)
                }
            }
        }

        /**
         * 合并「删除后清理浏览历史孤儿行」。
         *
         * purgeOrphans 要扫 files 与 view_history 两张全表，连续删 10 个文件就会被放大成 10 次全扫。
         * 这里合并成一次：删除动作停止 5 秒后才清理，期间继续删就顺延。
         * 孤儿行不影响正确性（未看过判定只认 files 表里仍存在的路径），只影响表体积，
         * 因此延时期间 ViewModel 被销毁、清理没跑也不会让功能出错。
         */
        private fun schedulePurgeOrphans() {
            purgeJob?.cancel()
            purgeJob =
                viewModelScope.launch(Dispatchers.IO) {
                    delay(PURGE_ORPHANS_DELAY_MS)
                    runCatching { viewHistoryDao.purgeOrphans() }
                }
        }

        private companion object {
            /** 删除动作停止后多久做一次孤儿清理（合并连续删除） */
            const val PURGE_ORPHANS_DELAY_MS = 5_000L

            /** 未看路径的分页大小：一次只读几百条，而不是整分类几万条（#17） */
            const val UNVIEWED_PAGE_LIMIT = 500
        }
    }
