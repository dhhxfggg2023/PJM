package com.dhhxfggg.pjm.ui.screen

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.CheckCheck
import com.composables.icons.lucide.Download
import com.composables.icons.lucide.LayoutGrid
import com.composables.icons.lucide.LayoutList
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pencil
import com.composables.icons.lucide.Square
import com.composables.icons.lucide.X
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ShareUtils
import com.dhhxfggg.pjm.ui.component.FileCard
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDeleteConfirmDialog
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmRenameDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.SelectableFileCard
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.CryptoViewModel
import com.dhhxfggg.pjm.ui.viewmodel.FileListItem
import com.dhhxfggg.pjm.ui.viewmodel.FileViewerViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 单个分类下的文件库页面：浏览、多选批处理与视图切换。
 *
 * 本页没有搜索功能：资源柜内文件统一以 UUID 命名，按文件名搜索没有意义；
 * 需要按名字查找请使用 `PjmFileBrowser`（浏览外部目录时文件名才可读）。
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
fun FileViewerScreen(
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
    LaunchedEffect(category) {
        // 只在不带大小筛选时判断：筛选后的列表条数与磁盘条数本来就不相等
        if (sizeMin != null || sizeMax != null) return@LaunchedEffect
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
            CenterAlignedTopAppBar(
                title = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            when {
                                uiState.isBatchMode -> stringResource(R.string.title_batch_mode)
                                sizeRangeLabel != null ->
                                    stringResource(R.string.size_filter_title, categoryDisplayName, sizeRangeLabel)
                                else -> categoryDisplayName
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (uiState.isBatchMode) {
                            Text(
                                text = stringResource(R.string.label_selected_count, selected.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
                navigationIcon = {
                    // 返回/退出多选是顶栏图标按钮，统一走 PjmIconButton（命中区 48dp 由组件负责）。
                    PjmIconButton(
                        icon = if (uiState.isBatchMode) Lucide.X else Lucide.ArrowLeft,
                        contentDescription = stringResource(if (uiState.isBatchMode) R.string.action_close else R.string.action_back),
                        onClick = {
                            if (uiState.isBatchMode) {
                                fileViewModel.setBatchMode(false)
                                selected = emptySet()
                            } else {
                                onBack()
                            }
                        },
                    )
                },
                actions = {
                    if (uiState.isBatchMode) {
                        val allFilteredFiles =
                            remember(flattenedItems) {
                                flattenedItems
                                    .asSequence()
                                    .filterIsInstance<FileListItem.FileItem>()
                                    .map { it.entity }
                                    .toList()
                            }
                        val isAllSelected = (selected.size == allFilteredFiles.size) && allFilteredFiles.isNotEmpty()
                        PjmIconButton(
                            icon = if (isAllSelected) Lucide.Square else Lucide.CheckCheck,
                            contentDescription = stringResource(R.string.action_select_all),
                            onClick = {
                                if (isAllSelected) {
                                    selected = emptySet()
                                    fileViewModel.setBatchMode(false)
                                } else {
                                    selected = allFilteredFiles.mapTo(HashSet()) { it.relativePath }
                                }
                            },
                        )
                        Spacer(Modifier.width(6.dp))

                        // 重命名只对「单选 + 非图片」出现：图片显示名固定是入库时间，改了也没意义。
                        // selected 会随 rememberSaveable 跨进程重建，而 flattenedItems 在数据库重新发流时
                        // 会短暂为空；只判断 selected.size == 1 就取首个元素，会在列表还没回来时越界崩溃，
                        // 因此用 singleOrNull 兜住。
                        val singleSelected = selectedFiles.singleOrNull()
                        if (singleSelected != null && !singleSelected.isImage) {
                            PjmIconButton(
                                icon = Lucide.Pencil,
                                contentDescription = stringResource(R.string.action_rename),
                                onClick = { renameTarget = singleSelected },
                            )
                            Spacer(Modifier.width(6.dp))
                        }

                        PjmIconButton(
                            icon = iconPack.actionShare,
                            contentDescription = stringResource(R.string.action_share),
                            onClick = {
                                // 分享到外部：用规范化显示名（PJM_入库时间.ext）生成可分享文件，磁盘原件不动
                                scope.launch {
                                    val namedFiles =
                                        withContext(Dispatchers.IO) {
                                            selectedFiles.map { FileUtils.obtainNamedShareFile(context, it) }
                                        }
                                    shareFiles(context, namedFiles, shareFilesMsg)
                                }
                            },
                        )
                        Spacer(Modifier.width(6.dp))

                        if ((category == CabinetManager.CAT_IMAGES) ||
                            (category == CabinetManager.CAT_VIDEOS) ||
                            (category == CabinetManager.CAT_AUDIOS) ||
                            (category == CabinetManager.CAT_BILI_VIDEOS)
                        ) {
                            PjmIconButton(
                                icon = Lucide.Download,
                                contentDescription = stringResource(R.string.action_export_to_gallery),
                                onClick = {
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
                            )
                            Spacer(Modifier.width(6.dp))
                        }

                        PjmIconButton(
                            icon = iconPack.actionDelete,
                            contentDescription = stringResource(R.string.action_delete),
                            danger = true,
                            onClick = { showBatchDeleteConfirmDialog = true },
                        )
                    } else {
                        // 带大小筛选进来时给一个「清除筛选」：清掉后就是普通的整个分类列表，
                        // 不用退回去再重新进一次文件库。
                        if (sizeRangeLabel != null && onClearSizeFilter != null) {
                            PjmIconButton(
                                icon = Lucide.X,
                                contentDescription = stringResource(R.string.size_filter_clear),
                                onClick = onClearSizeFilter,
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        PjmIconButton(
                            icon = if (settings.fileViewMode == "grid") Lucide.LayoutList else Lucide.LayoutGrid,
                            contentDescription =
                                stringResource(
                                    if (settings.fileViewMode == "grid") {
                                        R.string.cd_switch_to_list
                                    } else {
                                        R.string.cd_switch_to_grid
                                    },
                                ),
                            onClick = { settingsViewModel.toggleViewMode() },
                        )
                        // 多选统一由长按进入，不再额外放一个重复的按钮
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        containerColor = Color.Transparent,
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).padding(horizontal = 16.dp)) {
            // 快速滚动条状态（列表/网格各自独立，切换模式不重置位置）
            val listState = rememberLazyListState()
            val gridState = rememberLazyGridState()
            // 索引与磁盘不一致：说明这个分类显示不全，给一条明确提示与重建入口（#234）
            if (indexOutOfSync) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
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
                        PjmCircularProgress(strokeWidth = 3.dp)
                    }
                } else {
                    // 空分类：**必须**有内容，不能只留干净背景。
                    //
                    // 上一版这里是 `Box(Modifier.fillMaxSize())`，注释写着
                    // 「不显示图标与提示块」—— 实测后果是整屏一片空白，
                    // 用户停在「视频库」页面上什么也看不到：
                    // 分不清是加载失败、筛选没匹配、还是这个分类真的没东西。
                    // 而且再也看不到「怎么把东西放进来」的说明。
                    //
                    // 用统一的 PjmEmptyState，与其他空状态同一套语言。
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
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    var dragAnchor = -1
                                    var dragBase = emptySet<String>()
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { offset ->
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
                                                gridIndexAt(gridState, change.position)?.let { current ->
                                                    applySelectionRange(dragAnchor, current, dragBase)
                                                    change.consume()
                                                }
                                            }
                                        },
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
                                is FileListItem.FileItem -> {
                                    val isSelected = item.entity.relativePath in selected
                                    if (uiState.isBatchMode) {
                                        SelectableFileCard(
                                            fileEntity = item.entity,
                                            isSelected = isSelected,
                                            imageOnly = true,
                                            gridSpanCount = settings.gridSpanCount,
                                            onClick = { toggleSelection(item.entity) },
                                            modifier = Modifier.aspectRatio(1f),
                                        )
                                    } else {
                                        FileCard(
                                            fileEntity = item.entity,
                                            imageOnly = true,
                                            gridSpanCount = settings.gridSpanCount,
                                            onClick = {
                                                if (item.entity.extension == "pjm") {
                                                    fileForDetails = item.entity
                                                } else if (isViewerSupported(item.entity)) {
                                                    onNavigateToMediaDetail(item.entity.relativePath)
                                                } else {
                                                    scope.launch { openFile(context, item.entity) }
                                                }
                                            },
                                            isSelected = false,
                                            modifier = Modifier.aspectRatio(1f),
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
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    var dragAnchor = -1
                                    var dragBase = emptySet<String>()
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { offset ->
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
                                                listIndexAt(listState, change.position)?.let { current ->
                                                    applySelectionRange(dragAnchor, current, dragBase)
                                                    change.consume()
                                                }
                                            }
                                        },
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
                                is FileListItem.FileItem -> {
                                    val isSelected = item.entity.relativePath in selected
                                    FileCard(
                                        fileEntity = item.entity,
                                        isSelected = isSelected,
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
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.label_file_size, FileUtils.formatFileSize(entity.size)),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (entity.extension == "pjm") {
                    Spacer(Modifier.height(16.dp))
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
                MainApplication.applicationScope.launch { fileViewModel.deleteFiles(checked) }
            },
        )
    }
}

/**
 * 拖动滑块时显示的日期标签：取目标位置所在文件（或所在日期分组）的日期。
 */
private fun scrubLabelAt(
    items: List<FileListItem>,
    fraction: Float,
): String {
    if (items.isEmpty()) return ""
    val index = ((items.size - 1) * fraction).toInt().coerceIn(0, items.lastIndex)
    for (i in index downTo 0) {
        when (val item = items[i]) {
            is FileListItem.FileItem -> return FileUtils.formatFileTime(item.entity.lastModified).substringBefore(' ')
            is FileListItem.Header -> return item.date.substringBefore(' ')
        }
    }
    return ""
}

/** 哪些类型交给应用内查看器（其余走系统应用） */
private fun isViewerSupported(entity: FileEntity): Boolean =
    entity.isImage ||
        FileUtils.isVideoFile(entity.name) ||
        FileUtils.isAudioFile(entity.name) ||
        FileUtils.isTextFile(entity.name)

/**
 * 按日期分组的表头。
 *
 * @param date 已格式化的日期文本
 */
@Composable
fun DateHeader(date: String) {
    Text(
        text = date,
        modifier =
            Modifier
                .padding(vertical = 12.dp, horizontal = 4.dp)
                .fillMaxWidth(),
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
    )
}

/**
 * 快速滚动滑条：右侧细轨道 + 可拖动滑块。
 *
 * 三段式行为：
 * 1. 平时完全隐藏（alpha 0、不接管触摸），不挡列表、不误触；
 * 2. 列表一开始滚动就淡入，停手约 0.9 秒后淡出；
 * 3. 只有从滑块本身开始拖才会移动 —— 点轨道其它位置不会把进度「跳」过去。
 */
@Composable
private fun BoxScope.QuickScrollScrubber(
    totalItems: Int,
    scrollActive: Boolean,
    scrollFraction: () -> Float,
    onScrubToFraction: (Float) -> Unit,
    scrubLabel: (Float) -> String = { "" },
) {
    if (totalItems <= 1) return
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(scrollActive, dragging) {
        if (scrollActive || dragging) {
            shown = true
        } else {
            delay(900)
            shown = false
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(160),
        label = "quickScrollAlpha",
    )
    // 组合期不在 lambda 里直读 layoutInfo：滚动时它每帧都变，会把滑轨每帧重组。
    // 用 derivedStateOf 按「算出来的比例」去重，只有比例真的变了才重组；
    // scrollFraction 由调用方每帧重建 lambda，所以用 rememberUpdatedState 保持最新。
    val currentScrollFraction = rememberUpdatedState(scrollFraction)
    val liveFraction by remember {
        derivedStateOf { currentScrollFraction.value().coerceIn(0f, 1f) }
    }
    val thumbHeight = 48.dp
    // 隐藏时彻底不挂手势，触摸直接落到下面的列表上
    val gestureModifier =
        if (!shown) {
            Modifier
        } else {
            Modifier.pointerInput(totalItems) {
                val thumbPx = thumbHeight.toPx()
                val slopPx = 16.dp.toPx()
                detectDragGestures(
                    onDragStart = { offset ->
                        val current = scrollFraction().coerceIn(0f, 1f)
                        val top = (size.height - thumbPx) * current
                        // 命中滑块（含容差）才进入拖动
                        if (offset.y >= top - slopPx && offset.y <= top + thumbPx + slopPx) {
                            dragging = true
                            dragFraction = current
                        }
                    },
                    onDrag = { change, _ ->
                        if (dragging) {
                            change.consume()
                            dragFraction = (change.position.y / size.height).coerceIn(0f, 1f)
                            onScrubToFraction(dragFraction)
                        }
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                )
            }
        }
    BoxWithConstraints(
        modifier =
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(26.dp)
                .alpha(alpha)
                .then(gestureModifier),
    ) {
        val fraction = if (dragging) dragFraction else liveFraction
        Box(
            Modifier
                .fillMaxHeight()
                .width(3.dp)
                .align(Alignment.Center)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.outline.copy(alpha = if (dragging) 0.45f else 0.28f)),
        )
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 5.dp)
                .offset(y = (maxHeight - thumbHeight) * fraction)
                .width(16.dp)
                .height(thumbHeight)
                .clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)),
        )
        // 拖动时旁边冒一个小气泡，告诉你现在滑到哪一段时间了；松手立刻消失
        if (dragging) {
            val label = scrubLabel(fraction)
            if (label.isNotEmpty()) {
                Surface(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(
                                // 气泡贴近滑条左侧，字号 14sp，保证单行可读
                                x = (-40).dp,
                                y =
                                    ((maxHeight - thumbHeight) * fraction)
                                        .coerceIn(0.dp, (maxHeight - 40.dp).coerceAtLeast(0.dp)),
                            )
                            // 必须用 requiredWidthIn：气泡挂在 26dp 宽的滑条里，普通 widthIn 会被父约束
                            // 压到只剩几十 dp，只够显示一个字
                            .requiredWidthIn(max = 160.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f),
                    shadowElevation = 4.dp,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

/**
 * 用系统应用打开文件。
 *
 * 先用规范化显示名生成可分享文件（硬链接零拷贝，小文件走复制），
 * 外部应用看到的是规范名，磁盘原件不动。
 */
private suspend fun openFile(
    context: Context,
    fileEntity: FileEntity,
) {
    // obtainNamedShareFile 会遍历 cacheDir 并有最多 256MB 的复制兜底，
    // 在 onClick（主线程）直接调用时大文件会 ANR，因此放到 IO 线程。
    val file =
        withContext(Dispatchers.IO) { FileUtils.obtainNamedShareFile(context, fileEntity) }
    withContext(Dispatchers.Main) { FileUtils.openFileWithSystemApp(context, file) }
}

/**
 * 通过系统分享面板分享已解析成命名文件的条目。
 *
 * MIME 由 [ShareUtils] 依据真实文件类型推导（图片走图片大类通配，而非全通配）。
 * 用全通配类型会让 QQ、微信把多选图片当成「文件」而不是图片发送。
 *
 * @param shareFiles 已生成的可分享文件
 */
private fun shareFiles(
    context: Context,
    files: List<File>,
    chooserTitle: String,
    packFiles: (List<File>) -> File? = { null },
) {
    if (files.isEmpty()) return
    val (chooser, packed) =
        ShareUtils.createShareChooserWithPacking(context, files, chooserTitle, packFiles)
    if (packed) {
        AppNoticeBus.info(title = context.getString(R.string.toast_share_packed))
    } else {
        val (_, failed) = ShareUtils.toShareUris(context, files)
        if (failed.isNotEmpty()) {
            AppNoticeBus.warning(title = context.getString(R.string.toast_share_partial_failed, failed.size))
        }
    }
    if (chooser == null) {
        AppNoticeBus.warning(title = context.getString(R.string.toast_share_nothing_available))
        return
    }
    runCatching { context.startActivity(chooser) }
        .onFailure {
            PjmLogger.e("FileViewer", "No activity to handle share", it)
            AppNoticeBus.warning(title = context.getString(R.string.toast_share_nothing_available))
        }
}

/** 网格模式：触点坐标 → 条目下标（跨表头/空白返回 null） */
private fun gridIndexAt(
    state: LazyGridState,
    position: Offset,
): Int? =
    state.layoutInfo.visibleItemsInfo
        .firstOrNull { item ->
            position.x >= item.offset.x &&
                position.x <= item.offset.x + item.size.width &&
                position.y >= item.offset.y &&
                position.y <= item.offset.y + item.size.height
        }?.index

/** 列表模式：触点坐标 → 条目下标（LazyListItemInfo 只有纵向偏移） */
private fun listIndexAt(
    state: androidx.compose.foundation.lazy.LazyListState,
    position: Offset,
): Int? =
    state.layoutInfo.visibleItemsInfo
        .firstOrNull { item ->
            position.y >= item.offset && position.y <= item.offset + item.size
        }?.index
