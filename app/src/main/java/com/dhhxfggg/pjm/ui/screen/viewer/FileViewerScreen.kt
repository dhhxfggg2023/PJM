package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDeleteConfirmDialog
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmRenameDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.CryptoViewModel
import com.dhhxfggg.pjm.ui.viewmodel.FileListItem
import com.dhhxfggg.pjm.ui.viewmodel.FileViewerViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 「索引与磁盘不一致」复核间隔：给落库与列表刷新留出收尾时间 */
private const val IS_INDEX_CHECK_RETRY_MS = 1200L

/**
 * 拖选边缘自动滚动的阈值（单位 dp；在组合期按密度换算成 px）。
 *
 * 这两个值是手势物理参数，不是设计间距 —— 72dp 覆盖拇指停在上/下边缘的自然区域，
 * 28dp/帧 封顶避免一帧飞过十几行导致选区跳行。用常量而非裸 dp 是为了单一出处。
 */
private const val DRAG_EDGE_ZONE_DP = 72f
private const val DRAG_EDGE_SPEED_DP = 28f

/**
 * 单个分类下的文件库页面：浏览、多选批处理与视图切换。
 *
 * 本页没有搜索功能：资源柜内文件统一以 UUID 命名，按文件名搜索没有意义；
 * 需要按名字查找请使用 `PjmFileBrowser`（浏览外部目录时文件名才可读）。
 *
 * 本文件只保留状态管理与布局编排；拆出去的纯 UI 块：
 * - [FileViewerTopBar]（顶栏与多选操作栏）
 * - [DateHeader] / [FileViewerGridCell] / [FileViewerListCell]（条目渲染）
 * - [QuickScrollScrubber]（右侧快速滚动条）
 * - `openFile` / `shareFiles` / `isViewerSupported` / `gridIndexAt` / `listIndexAt`（无状态动作）
 *
 * @param category 分类键（如 images、videos）
 * @param sizeMin 下界（含）。null 表示不按大小过滤，即普通文件库；
 *                从热力图「单个文件大小分布」点某一档进来时才有值
 * @param sizeMax 上界（不含）。null 或 [Long.MAX_VALUE] 表示无上限，即最后一档「X 以上」
 * @param onClearSizeFilter 标题栏「清除筛选」的回调；为 null 时不显示该按钮
 * @param bottomPadding 页面底部的内边距，用于避开浮动底栏
 * @param settingsViewModel 界面设置
 * @param fileViewModel 文件操作
 * @param cryptoViewModel 加解密操作
 * @param onNavigateToMediaDetail 跳转到媒体详情页
 * @param onBack 返回上一页
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun FileViewerScreen(
    category: String,
    sizeMin: Long? = null,
    sizeMax: Long? = null,
    onClearSizeFilter: (() -> Unit)? = null,
    bottomPadding: Dp = 0.dp,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    fileViewModel: FileViewerViewModel = hiltViewModel(),
    cryptoViewModel: CryptoViewModel = hiltViewModel(LocalActivity.current as ComponentActivity),
    onNavigateToMediaDetail: (String) -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val exportSuccessMsg = stringResource(R.string.status_export_success)
    // Compose lint 禁止在组合作用域用 LocalContext.current 取资源（LocalContextGetResourceValueCall），
    // 因此提前取好文案与模板；模板不带参数时取回的是原始 "%1$d/%2$d"，运行时再格式化。
    val exportFailedMsg = stringResource(R.string.error_export_failed_simple)
    val exportPartialTemplate = stringResource(R.string.status_export_partial)
    val shareFilesMsg = stringResource(R.string.chooser_title_share_files)
    val indexRebuiltMsg = stringResource(R.string.msg_index_rebuilt)
    val indexRebuildFailedMsg = stringResource(R.string.msg_index_rebuild_failed)

    // 长按卡片重命名（只改库里的显示名）；库里不放「⋮」，那个入口只属于发现页
    var renameTarget by remember { mutableStateOf<FileEntity?>(null) }

    val iconPack = rememberIconPack()

    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val settings = settingsState.settings

    val uiState by fileViewModel.uiState.collectAsStateWithLifecycle()
    // 区间也必须进 remember 的 key：否则在同一页面里换区间不会重新取流，读到的是上一个区间的列表
    val flattenedItemsFlow by
        remember(category, sizeMin, sizeMax) {
            fileViewModel.getFlattenedFiles(category, sizeMin, sizeMax)
        }.collectAsStateWithLifecycle()
    // null = 查询还没回来（显示加载圈）；empty = 真的没有文件（显示空状态）
    val filesStillLoading = flattenedItemsFlow == null
    val flattenedItems = flattenedItemsFlow ?: emptyList()

    // 自动找回逻辑：进入分类时如果为空，尝试从物理路径同步
    LaunchedEffect(category) {
        fileViewModel.syncIfEmpty(category)
    }

    // 选区只存路径集合：拖选时整份替换一次，避免每帧 clear 再 addAll
    val selectionSaver =
        remember {
            listSaver<Set<String>, String>(
                save = { it.toList() },
                restore = { it.toSet() },
            )
        }
    var selected by rememberSaveable(stateSaver = selectionSaver) { mutableStateOf(emptySet<String>()) }
    // 选区与当前列表求交集：进程恢复后 selected 里可能留着已被删除或已被筛掉的路径，
    // 不求交集就会出现「已选 N 个」却拿不出任何文件、删除按钮带着空清单弹确认框（#235）。
    // 只在列表加载完之后做：加载中列表为空，这时求交会把选区全清掉。
    LaunchedEffect(flattenedItems, filesStillLoading) {
        if (filesStillLoading || selected.isEmpty()) return@LaunchedEffect
        val available =
            flattenedItems
                .mapNotNull { (it as? FileListItem.FileItem)?.entity?.relativePath }
                .toSet()
        val intersect = selected intersect available
        if (intersect != selected) selected = intersect
    }
    // 索引与磁盘不一致（分类显示不全）时给出提示与重建入口（#234）
    var indexOutOfSync by remember(category) { mutableStateOf(false) }
    var rebuildingIndex by remember(category) { mutableStateOf(false) }
    // 「索引与磁盘不一致」是一个**诊断结论**，不是实时读数：导入时文件先落盘、
    // 索引随后才逐条写入，两者条数天然会短暂不等。这时候弹出「可能没有显示全部文件」，
    // 等于在用户正在导入的过程中报一个假故障 —— 而它本身就说明「每导入一个应该立刻出现」。
    // 所以只在没有操作在跑、并且复核一次仍然不符时才下结论。
    val activeTasks by CabinetTasks.activeTasks.collectAsStateWithLifecycle()
    val operationsRunning = activeTasks.any { it.isActive } || CabinetTasks.isOperationActive
    LaunchedEffect(category, sizeMin, sizeMax, operationsRunning) {
        // 只在不带大小筛选时判断：筛选后的列表条数与磁盘条数本来就不相等
        if (sizeMin != null || sizeMax != null) return@LaunchedEffect
        if (operationsRunning) {
            // 有任务在跑：先撤掉上一次的结论，等任务结束（operationsRunning 变 false）再复核
            indexOutOfSync = false
            return@LaunchedEffect
        }
        if (!fileViewModel.isIndexOutOfSync(category)) {
            indexOutOfSync = false
            return@LaunchedEffect
        }
        // 仍然不符：给落库/刷新留出一点时间再复核一次，把「刚收尾」的瞬态排除掉
        delay(IS_INDEX_CHECK_RETRY_MS)
        indexOutOfSync = fileViewModel.isIndexOutOfSync(category)
    }
    // 真正需要实体时（分享/导出/删除/重命名）再按当前列表解析；卡片判定直接用 selected.contains（O(1)）
    val selectedFiles: List<FileEntity> by remember(flattenedItems) {
        derivedStateOf {
            if (selected.isEmpty()) {
                emptyList<FileEntity>()
            } else {
                flattenedItems.mapNotNull { (it as? FileListItem.FileItem)?.entity }.filter { it.relativePath in selected }
            }
        }
    }

    var fileForDetails by remember { mutableStateOf<FileEntity?>(null) }
    var showBatchDeleteConfirmDialog by remember { mutableStateOf(value = false) }

    // 相册式「长按后滑动连续多选」：用最新列表做命中测试（列表变化时不重启手势）
    val itemsState = rememberUpdatedState(flattenedItems)
    // 选区 = 「起点行 → 当前触点的整段」（含中间每一行、跳过日期表头），
    // 而不是手指路过的那些：快速滑动时指针事件会跳行，逐项添加必然漏选。
    val applySelectionRange =
        remember(itemsState) {
            { anchor: Int, current: Int, base: Set<String> ->
                if (anchor < 0 || current < 0) {
                    Unit
                } else {
                    val items = itemsState.value
                    val lo = minOf(anchor, current).coerceAtLeast(0)
                    val hi = maxOf(anchor, current).coerceAtMost(items.lastIndex)
                    // 拖拽前已勾选的保持勾选，区间内的补进来，区间外的旧勾选不动；
                    // 组装好新集合后一次赋值（拖选每帧都会走到这里）。
                    val next = HashSet<String>(hi - lo + 1 + base.size)
                    next.addAll(base)
                    for (i in lo..hi) {
                        (items.getOrNull(i) as? FileListItem.FileItem)?.let { next.add(it.entity.relativePath) }
                    }
                    selected = next
                }
            }
        }

    // 长按松手时 combinedClickable 还会补发一次点击：记录「这一项在此时间点之前不要反选」
    var suppressLongPressClick by remember { mutableStateOf<Pair<String, Long>?>(null) }

    // 相册式边缘自动滚动：手指停在列表上/下边缘时持续滚动，选区跟着视野继续延伸。
    // 用独立的协程循环驱动，而不是在 pointerInput 里同步 scrollBy —— 后者会与 Lazy 的
    // 滚动争用同一帧，表现为「卡住不动」。滚动量按到边缘的距离渐进，越贴边越快。
    val edgeScrollJob = remember { mutableStateOf<Job?>(null) }
    val stopEdgeScroll =
        remember {
            {
                edgeScrollJob.value?.cancel()
                edgeScrollJob.value = null
                Unit
            }
        }
    // 边缘判定带宽与最大滚动速度：贴边越近滚得越快，但每帧封顶防止一下子飞过几十行。
    val edgeZonePx = with(LocalDensity.current) { DRAG_EDGE_ZONE_DP.dp.toPx() }
    val edgeMaxPxPerFrame = with(LocalDensity.current) { DRAG_EDGE_SPEED_DP.dp.toPx() }
    DisposableEffect(Unit) { onDispose { stopEdgeScroll() } }

    val toggleSelection =
        remember {
            { file: FileEntity ->
                val pending = suppressLongPressClick
                if (pending != null && pending.first == file.relativePath && System.currentTimeMillis() <= pending.second) {
                    // 长按已经把它选中了，这次点击什么都不做
                } else {
                    selected =
                        if (file.relativePath in selected) {
                            selected - file.relativePath
                        } else {
                            selected + file.relativePath
                        }
                    if (selected.isEmpty()) {
                        fileViewModel.setBatchMode(false)
                    }
                }
            }
        }

    val categoryDisplayName =
        when (category) {
            CabinetManager.CAT_PJM -> stringResource(R.string.cat_pjm_display)
            CabinetManager.CAT_BILI_VIDEOS -> stringResource(R.string.mode_bili_videos)
            CabinetManager.CAT_IMAGES -> stringResource(R.string.cat_images_display)
            CabinetManager.CAT_VIDEOS -> stringResource(R.string.cat_videos_display)
            CabinetManager.CAT_TEXTS -> stringResource(R.string.cat_texts_display)
            CabinetManager.CAT_AUDIOS -> stringResource(R.string.cat_audios_display)
            else -> stringResource(R.string.cat_others_display)
        }

    // 大小区间的可读文案（"1.2 MB – 3.4 MB"、"3.4 MB 以上"）；无筛选时为 null，
    // 标题与清除按钮都由它决定，普通文件库的外观与行为不受影响。
    val sizeRangeLabel: String? =
        sizeMin?.let { min ->
            val head = FileUtils.formatFileSize(min)
            if (sizeMax == null || sizeMax == Long.MAX_VALUE) {
                stringResource(R.string.size_filter_range_up, head)
            } else {
                stringResource(R.string.size_filter_range, head, FileUtils.formatFileSize(sizeMax))
            }
        }

    Scaffold(
        topBar = {
            FileViewerTopBar(
                categoryDisplayName = categoryDisplayName,
                sizeRangeLabel = sizeRangeLabel,
                isBatchMode = uiState.isBatchMode,
                selectedCount = selected.size,
                items = flattenedItems,
                singleSelectedFile = selectedFiles.singleOrNull(),
                showExportAction =
                    category == CabinetManager.CAT_IMAGES ||
                        category == CabinetManager.CAT_VIDEOS ||
                        category == CabinetManager.CAT_AUDIOS ||
                        category == CabinetManager.CAT_BILI_VIDEOS,
                showClearSizeFilter = sizeRangeLabel != null && onClearSizeFilter != null,
                isGridView = settings.fileViewMode == "grid",
                iconPack = iconPack,
                onBack = onBack,
                onExitBatchMode = {
                    fileViewModel.setBatchMode(false)
                    selected = emptySet()
                },
                onSelectAll = { files -> selected = files.mapTo(HashSet()) { it.relativePath } },
                onRename = { renameTarget = it },
                onShare = {
                    // 分享到外部：用规范化显示名（PJM_入库时间.ext）生成可分享文件，磁盘原件不动
                    scope.launch {
                        val namedFiles =
                            withContext(Dispatchers.IO) {
                                selectedFiles.map { FileUtils.obtainNamedShareFile(context, it) }
                            }
                        shareFiles(context, namedFiles, shareFilesMsg)
                    }
                },
                onExport = {
                    scope.launch(Dispatchers.IO) {
                        var count = 0
                        selectedFiles.forEach {
                            // 导出到相册：文件名统一为规范显示名（PJM_入库时间.ext）
                            val named = FileUtils.obtainNamedShareFile(context, it)
                            if (FileUtils.exportToPublicDirectory(
                                    context,
                                    named,
                                    FileUtils.normalizedDisplayName(it),
                                )
                            ) {
                                count++
                            }
                        }
                        withContext(Dispatchers.Main) {
                            // 必须区分全部失败与部分成功：统计了成功数却不使用，会连全部失败都提示「成功导出」。
                            val message =
                                when {
                                    count == 0 -> exportFailedMsg
                                    count < selectedFiles.size ->
                                        String.format(java.util.Locale.US, exportPartialTemplate, count, selectedFiles.size)
                                    else -> exportSuccessMsg
                                }
                            AppNoticeBus.success(title = message)
                            if (count > 0) {
                                selected = emptySet()
                                fileViewModel.setBatchMode(false)
                            }
                        }
                    }
                },
                onDelete = { showBatchDeleteConfirmDialog = true },
                onClearSizeFilter = { onClearSizeFilter?.invoke() },
                onToggleViewMode = { settingsViewModel.toggleViewMode() },
            )
        },
        containerColor = Color.Transparent,
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).padding(horizontal = PjmSpacing.ScreenGutter)) {
            // 快速滚动条状态（列表/网格各自独立，切换模式不重置位置）
            val listState = rememberLazyListState()
            val gridState = rememberLazyGridState()
            // 索引与磁盘不一致：说明这个分类显示不全，给一条明确提示与重建入口（#234）
            if (indexOutOfSync) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Small),
                    shape = AppShapes.item,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = PjmSpacing.Roomy, end = PjmSpacing.Tight, top = PjmSpacing.Small, bottom = PjmSpacing.Small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.msg_index_out_of_sync),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        // 「重建索引」是次选动作（旁边就是提示文案），用弱化的文字档，不抢视线。
                        TextActionButton(
                            text = stringResource(R.string.action_rebuild_index),
                            enabled = !rebuildingIndex,
                            onClick = {
                                rebuildingIndex = true
                                fileViewModel.rebuildIndexFromDisk { ok ->
                                    rebuildingIndex = false
                                    if (ok) {
                                        indexOutOfSync = false
                                        AppNoticeBus.success(title = indexRebuiltMsg)
                                    } else {
                                        AppNoticeBus.warning(title = indexRebuildFailedMsg)
                                    }
                                }
                            },
                        )
                    }
                }
            }
            if (flattenedItems.isEmpty()) {
                if (filesStillLoading) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        PjmCircularProgress(strokeWidth = PjmStroke.Ring)
                    }
                } else {
                    // 空分类：**必须**有内容，不能只留干净背景。
                    //
                    // 只放一个空 `Box(Modifier.fillMaxSize())` 的后果是整屏一片空白，
                    // 用户停在「视频库」页面上什么也看不到：
                    // 分不清是加载失败、筛选没匹配、还是这个分类真的没东西。
                    // 而且再也看不到「怎么把东西放进来」的说明。
                    //
                    // 所以用统一的 PjmEmptyState，与其他空状态同一套语言。
                    // 带大小筛选进来时空的原因不同，文案要分开说。
                    Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.ScreenGutter),
                        contentAlignment = Alignment.Center,
                    ) {
                        PjmEmptyState(
                            icon = if (sizeMin != null || sizeMax != null) iconPack.stateSearchEmpty else iconPack.stateEmpty,
                            title =
                                if (sizeMin != null || sizeMax != null) {
                                    stringResource(R.string.file_viewer_empty_filtered_title)
                                } else {
                                    stringResource(R.string.empty_cabinet_msg)
                                },
                            description =
                                if (sizeMin != null || sizeMax != null) {
                                    stringResource(R.string.file_viewer_empty_filtered_hint)
                                } else {
                                    stringResource(R.string.empty_cabinet_hint)
                                },
                            actionLabel =
                                if (sizeMin != null || sizeMax != null) {
                                    stringResource(R.string.size_filter_clear)
                                } else {
                                    null
                                },
                            onAction = onClearSizeFilter,
                        )
                    }
                }
            } else if (settings.fileViewMode == "grid") {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(settings.gridSpanCount),
                        verticalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                        horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    var dragAnchor = -1
                                    var dragBase = emptySet<String>()
                                    var lastFingerX = 0f
                                    var lastFingerY = 0f
                                    var areaHeight = 0

                                    fun updateEdgeScroll() {
                                        if (dragAnchor < 0) return
                                        val dy = dragScrollDelta(lastFingerY, 0f, areaHeight.toFloat(), edgeZonePx, edgeMaxPxPerFrame)
                                        val atBound =
                                            (dy > 0f && !gridState.canScrollForward) ||
                                                (dy < 0f && !gridState.canScrollBackward)
                                        if (dy == 0f || atBound) {
                                            stopEdgeScroll()
                                            return
                                        }
                                        if (edgeScrollJob.value?.isActive == true) return
                                        edgeScrollJob.value =
                                            scope.launch {
                                                while (isActive) {
                                                    val frameDy = dragScrollDelta(lastFingerY, 0f, areaHeight.toFloat(), edgeZonePx, edgeMaxPxPerFrame)
                                                    if (frameDy == 0f) break
                                                    gridState.scroll { scrollBy(frameDy * 0.5f) }
                                                    gridIndexAt(gridState, Offset(lastFingerX, lastFingerY))?.let { current ->
                                                        applySelectionRange(dragAnchor, current, dragBase)
                                                    }
                                                    delay(16)
                                                }
                                            }
                                    }
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { offset ->
                                            areaHeight = size.height
                                            lastFingerX = offset.x
                                            lastFingerY = offset.y
                                            val anchor = gridIndexAt(gridState, offset) ?: -1
                                            if (anchor >= 0) {
                                                dragAnchor = anchor
                                                dragBase = selected
                                                fileViewModel.setBatchMode(true)
                                                applySelectionRange(anchor, anchor, dragBase)
                                                // 长按后原地松手：combinedClickable 还会补一次 click，
                                                // 那次 click 会把刚选中的这一项反选掉。记 600ms 把它吞掉。
                                                (itemsState.value.getOrNull(anchor) as? FileListItem.FileItem)?.let {
                                                    suppressLongPressClick = it.entity.relativePath to (System.currentTimeMillis() + 600L)
                                                }
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            if (dragAnchor >= 0) {
                                                lastFingerX = change.position.x
                                                lastFingerY = change.position.y
                                                gridIndexAt(gridState, change.position)?.let { current ->
                                                    applySelectionRange(dragAnchor, current, dragBase)
                                                }
                                                updateEdgeScroll()
                                                change.consume()
                                            }
                                        },
                                        onDragEnd = { stopEdgeScroll() },
                                        onDragCancel = { stopEdgeScroll() },
                                    )
                                },
                    ) {
                        itemsIndexed(
                            items = flattenedItems,
                            key = { _, item ->
                                when (item) {
                                    is FileListItem.Header -> item.date
                                    is FileListItem.FileItem -> item.entity.relativePath
                                }
                            },
                            span = { _, item ->
                                when (item) {
                                    is FileListItem.Header -> GridItemSpan(maxLineSpan)
                                    is FileListItem.FileItem -> GridItemSpan(1)
                                }
                            },
                            contentType = { _, item -> item::class.java },
                        ) { _, item ->
                            when (item) {
                                is FileListItem.Header -> DateHeader(item.date)
                                is FileListItem.FileItem ->
                                    FileViewerGridCell(
                                        entity = item.entity,
                                        isSelected = item.entity.relativePath in selected,
                                        isBatchMode = uiState.isBatchMode,
                                        gridSpanCount = settings.gridSpanCount,
                                        onClick = {
                                            if (uiState.isBatchMode) {
                                                toggleSelection(item.entity)
                                            } else if (item.entity.extension == "pjm") {
                                                fileForDetails = item.entity
                                            } else if (isViewerSupported(item.entity)) {
                                                onNavigateToMediaDetail(item.entity.relativePath)
                                            } else {
                                                scope.launch { openFile(context, item.entity) }
                                            }
                                        },
                                        // 长按 = 选中并进入多选；重命名移到多选工具条上的按钮
                                        onLongClick = {
                                            if (!uiState.isBatchMode) {
                                                fileViewModel.setBatchMode(true)
                                                if (item.entity.relativePath !in selected) {
                                                    selected = selected + item.entity.relativePath
                                                }
                                            }
                                        },
                                    )
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(bottomPadding + 32.dp)) }
                    }
                    QuickScrollScrubber(
                        totalItems = flattenedItems.size,
                        scrollActive = gridState.isScrollInProgress,
                        scrollFraction = {
                            // 按实际可滚动距离计算进度：用「首个可见项 / 最后一项」估算时，
                            // 滑到底时首个可见项还差一屏，进度条永远到不了底。
                            val visible =
                                gridState.layoutInfo.visibleItemsInfo.size
                                    .coerceAtLeast(1)
                            when {
                                flattenedItems.size <= 1 -> 0f
                                !gridState.canScrollForward -> 1f
                                else ->
                                    (
                                        gridState.firstVisibleItemIndex.toFloat() /
                                            (flattenedItems.size - visible).coerceAtLeast(1)
                                    ).coerceIn(0f, 1f)
                            }
                        },
                        onScrubToFraction = { f ->
                            val target = ((flattenedItems.size - 1) * f).toInt().coerceAtLeast(0)
                            scope.launch { gridState.scrollToItem(target) }
                        },
                        scrubLabel = { f -> scrubLabelAt(flattenedItems, f) },
                    )
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    var dragAnchor = -1
                                    var dragBase = emptySet<String>()
                                    var lastFingerX = 0f
                                    var lastFingerY = 0f
                                    var areaHeight = 0

                                    fun updateEdgeScroll() {
                                        if (dragAnchor < 0) return
                                        val dy = dragScrollDelta(lastFingerY, 0f, areaHeight.toFloat(), edgeZonePx, edgeMaxPxPerFrame)
                                        val atBound =
                                            (dy > 0f && !listState.canScrollForward) ||
                                                (dy < 0f && !listState.canScrollBackward)
                                        if (dy == 0f || atBound) {
                                            stopEdgeScroll()
                                            return
                                        }
                                        if (edgeScrollJob.value?.isActive == true) return
                                        edgeScrollJob.value =
                                            scope.launch {
                                                while (isActive) {
                                                    val frameDy = dragScrollDelta(lastFingerY, 0f, areaHeight.toFloat(), edgeZonePx, edgeMaxPxPerFrame)
                                                    if (frameDy == 0f) break
                                                    listState.scroll { scrollBy(frameDy * 0.5f) }
                                                    listIndexAt(listState, Offset(lastFingerX, lastFingerY))?.let { current ->
                                                        applySelectionRange(dragAnchor, current, dragBase)
                                                    }
                                                    delay(16)
                                                }
                                            }
                                    }
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { offset ->
                                            areaHeight = size.height
                                            lastFingerX = offset.x
                                            lastFingerY = offset.y
                                            val anchor = listIndexAt(listState, offset) ?: -1
                                            if (anchor >= 0) {
                                                dragAnchor = anchor
                                                dragBase = selected
                                                fileViewModel.setBatchMode(true)
                                                applySelectionRange(anchor, anchor, dragBase)
                                                // 长按后原地松手：combinedClickable 还会补一次 click，
                                                // 那次 click 会把刚选中的这一项反选掉。记 600ms 把它吞掉。
                                                (itemsState.value.getOrNull(anchor) as? FileListItem.FileItem)?.let {
                                                    suppressLongPressClick = it.entity.relativePath to (System.currentTimeMillis() + 600L)
                                                }
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            if (dragAnchor >= 0) {
                                                lastFingerX = change.position.x
                                                lastFingerY = change.position.y
                                                listIndexAt(listState, change.position)?.let { current ->
                                                    applySelectionRange(dragAnchor, current, dragBase)
                                                }
                                                updateEdgeScroll()
                                                change.consume()
                                            }
                                        },
                                        onDragEnd = { stopEdgeScroll() },
                                        onDragCancel = { stopEdgeScroll() },
                                    )
                                },
                    ) {
                        itemsIndexed(
                            items = flattenedItems,
                            key = { _, item ->
                                when (item) {
                                    is FileListItem.Header -> item.date
                                    is FileListItem.FileItem -> item.entity.relativePath
                                }
                            },
                            contentType = { _, item -> item::class.java },
                        ) { _, item ->
                            when (item) {
                                is FileListItem.Header -> DateHeader(item.date)
                                is FileListItem.FileItem ->
                                    FileViewerListCell(
                                        entity = item.entity,
                                        isSelected = item.entity.relativePath in selected,
                                        // 长按 = 选中并进入多选；重命名移到多选工具条上的按钮
                                        onLongClick = {
                                            if (!uiState.isBatchMode) {
                                                fileViewModel.setBatchMode(true)
                                                if (item.entity.relativePath !in selected) {
                                                    selected = selected + item.entity.relativePath
                                                }
                                            }
                                        },
                                        onClick = {
                                            if (uiState.isBatchMode) {
                                                toggleSelection(item.entity)
                                            } else if (item.entity.extension == "pjm") {
                                                fileForDetails = item.entity
                                            } else if (isViewerSupported(item.entity)) {
                                                onNavigateToMediaDetail(item.entity.relativePath)
                                            } else {
                                                scope.launch { openFile(context, item.entity) }
                                            }
                                        },
                                    )
                            }
                        }
                        item { Spacer(Modifier.height(bottomPadding + 32.dp)) }
                    }
                    QuickScrollScrubber(
                        totalItems = flattenedItems.size,
                        scrollActive = listState.isScrollInProgress,
                        scrollFraction = {
                            val visible =
                                listState.layoutInfo.visibleItemsInfo.size
                                    .coerceAtLeast(1)
                            when {
                                flattenedItems.size <= 1 -> 0f
                                !listState.canScrollForward -> 1f
                                else ->
                                    (
                                        listState.firstVisibleItemIndex.toFloat() /
                                            (flattenedItems.size - visible).coerceAtLeast(1)
                                    ).coerceIn(0f, 1f)
                            }
                        },
                        onScrubToFraction = { f ->
                            val target = ((flattenedItems.size - 1) * f).toInt().coerceAtLeast(0)
                            scope.launch { listState.scrollToItem(target) }
                        },
                        scrubLabel = { f -> scrubLabelAt(flattenedItems, f) },
                    )
                }
            }
        }
    }

    fileForDetails?.let { entity ->
        // 统一改用毛玻璃弹窗容器，避免这一处的系统 AlertDialog 与全 App 风格不一致
        PjmAeroDialog(
            onDismissRequest = { fileForDetails = null },
            title = stringResource(R.string.dialog_title_details),
            confirmButton = {
                if (entity.extension == "pjm") {
                    // 详情弹窗的确认操作 = 本弹窗唯一的主操作，走主操作档。
                    PrimaryActionButton(
                        text = stringResource(R.string.action_extract_now),
                        onClick = {
                            fileForDetails = null
                            fileViewModel.extractPjmToCabinet(entity)
                        },
                    )
                } else {
                    PrimaryActionButton(
                        text = stringResource(R.string.action_open),
                        onClick = {
                            if (isViewerSupported(entity)) {
                                onNavigateToMediaDetail(entity.relativePath)
                            } else {
                                scope.launch { openFile(context, entity) }
                            }
                            fileForDetails = null
                        },
                    )
                }
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_close), onClick = { fileForDetails = null }) },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.label_file_name_prefix, FileUtils.normalizedDisplayName(entity)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(PjmSpacing.Hair))
                Text(
                    stringResource(R.string.label_file_size, FileUtils.formatFileSize(entity.size)),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (entity.extension == "pjm") {
                    Spacer(modifier = Modifier.height(PjmSpacing.ScreenGutter))
                    Text(
                        text = stringResource(R.string.msg_pjm_archive_info),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }

    renameTarget?.let { entity ->
        PjmRenameDialog(
            // 预填界面上看到的显示名（图片为入库时间），而不是数据库里可能仍是 UUID 的 name
            initialName = FileUtils.normalizedDisplayName(entity),
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                fileViewModel.renameDisplayName(entity, newName)
                renameTarget = null
                // 改完名就退出多选，省得再按一次返回
                selected = emptySet()
                fileViewModel.setBatchMode(false)
            },
        )
    }

    // 多选状态下，系统返回（手势/按键）先退出多选，而不是直接退出页面
    BackHandler(enabled = uiState.isBatchMode) {
        selected = emptySet()
        fileViewModel.setBatchMode(false)
    }

    if (showBatchDeleteConfirmDialog) {
        val candidates = selectedFiles.toList()
        // 统一使用可勾选的批量删除确认弹窗，避免误删
        PjmDeleteConfirmDialog(
            title = stringResource(R.string.dialog_title_shred_confirm),
            candidates = candidates,
            message = stringResource(R.string.msg_delete_select_hint),
            onDismiss = { showBatchDeleteConfirmDialog = false },
            // 参数改名为 checked：外层有同名 state（selected 选区），避免遮蔽后误写
            onConfirm = { checked ->
                showBatchDeleteConfirmDialog = false
                fileViewModel.setBatchMode(false)
                selected = emptySet()
                // 挂在 applicationScope 而不是 rememberCoroutineScope：
                // 用户点完删除常常立刻退出这个页面，页面级的 scope 会随组合销毁而取消，
                // 删到一半停住 —— 一半文件没了、一半还在，索引也得重扫。
                // 放到进程级 scope 上让删除完整跑完。
                //
                // 任务占位（tryBeginOperation）的释放走 deleteFiles 的 finally，
                // 只有进程被杀才会留下；而占位本身只存在于进程内存里，进程结束就一起没了，
                // 不存在「下次启动被幽灵占位挡住」。
                MainApplication.applicationScope.launch { fileViewModel.deleteFiles(checked) }
            },
        )
    }
}
