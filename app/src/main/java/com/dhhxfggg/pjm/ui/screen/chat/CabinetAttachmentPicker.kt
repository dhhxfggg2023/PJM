package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.FileThumbnail
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.thumbnailSizeFor
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 从资源柜挑附件。
 *
 * ### 为什么不能像文件库那样一次把分类查完
 * 资源柜里几万个文件是常态（用户自己说的「无穷多」）。一次查出整分类再铺进列表
 * 有三个代价：查询本身几十 MB、排序要全表扫、每进一次选择器都要重来一遍。
 * 这里用**键集分页**（`WHERE id > ? ORDER BY id LIMIT n`，走 `(category, id)` 复合索引）：
 * 滑到底再取下一页，内存里永远只有几十条。
 *
 * ### 为什么搜索也走分页
 * 搜索是 `LIKE` 扫描，用不上索引。一次取五千条再在内存里过滤，
 * 打开选择器就会卡住；按键集一页 60 条取，第一批结果的出现时间与库大小无关。
 *
 * ### 选中语义
 * 多选、可跨类型（图片 + 文档 + 视频一起发）。选中的项**只记引用**，
 * 一个字节都不复制 —— 这是「库里的文件」与「相册来的文件」最大的区别。
 *
 * ### 为什么是缩略图网格而不是一行一条
 * 一行一条时只有类型图标 + 文件名，「从资源柜发张图」就变成靠文件名猜哪张是哪张。
 * 相册从不要求你在看不到图的情况下选图，所以这里图片/视频直接画缩略图，
 * 其它类型画类型图标占同样的格子 —— 两类在同一次多选里都成立。
 */
@Composable
internal fun CabinetAttachmentPicker(
    iconPack: IconPack,
    onDismiss: () -> Unit,
    onConfirm: (List<FileEntity>) -> Unit,
    viewModel: CabinetPickerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf(setOf<String>()) }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_pick_from_cabinet),
        confirmButton = {
            TextActionButton(
                text = stringResource(R.string.chat_attachment_confirm, selected.size),
                onClick = {
                    val picked = state.items.filter { it.relativePath in selected }
                    if (picked.isNotEmpty()) onConfirm(picked)
                },
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.ai_cancel),
                onClick = onDismiss,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 分类筛选：只列库里真实存在的分类，避免点进去全是空的
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(state.categories, key = { it }) { category ->
                    PjmChip(
                        selected = category == state.category,
                        onClick = { viewModel.selectCategory(category) },
                        label =
                            if (category == PICKER_ALL) {
                                stringResource(R.string.chat_attachment_all)
                            } else {
                                categoryLabel(category)
                            },
                    )
                }
            }
            PjmTextField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                modifier = Modifier.fillMaxWidth().padding(top = PjmSpacing.Small),
                label = stringResource(R.string.chat_attachment_search),
                singleLine = true,
            )
            Box(modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 380.dp)) {
                when {
                    state.loading && state.items.isEmpty() ->
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            PjmCircularProgress()
                        }

                    state.items.isEmpty() ->
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = stringResource(R.string.chat_attachment_picker_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                    else ->
                        PickerGrid(
                            state = state,
                            iconPack = iconPack,
                            selected = selected,
                            onToggle = { entity ->
                                selected =
                                    if (entity.relativePath in selected) {
                                        selected - entity.relativePath
                                    } else {
                                        selected + entity.relativePath
                                    }
                            },
                            onLoadMore = viewModel::loadMore,
                        )
                }
            }
        }
    }
}

@Composable
private fun PickerGrid(
    state: CabinetPickerState,
    iconPack: IconPack,
    selected: Set<String>,
    onToggle: (FileEntity) -> Unit,
    onLoadMore: () -> Unit,
) {
    val gridState = rememberLazyGridState()
    // 滑到倒数第 8 格就取下一页：提前一屏取，用户感觉不到「分页」。
    // 判据用 totalItemsCount 而不是组合期捕获的 items.size ——
    // 后者在 effect 里永远是第一次组合时的值，也就是永远为 0、永远在要下一页。
    LaunchedEffect(gridState) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            last >= info.totalItemsCount - PREFETCH_DISTANCE
        }.distinctUntilChanged()
            .collect { nearEnd -> if (nearEnd) onLoadMore() }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(PICKER_COLUMNS),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
        verticalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
    ) {
        items(state.items, key = { it.relativePath }) { entity ->
            PickerTile(
                entity = entity,
                iconPack = iconPack,
                checked = entity.relativePath in selected,
                onClick = { onToggle(entity) },
            )
        }
        if (state.hasMore) {
            item(key = "loading-more", span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(PjmSpacing.Small),
                    contentAlignment = Alignment.Center,
                ) {
                    PjmCircularProgress()
                }
            }
        }
    }
}

/**
 * 一个格子：图片/视频画缩略图，其它类型画类型图标；右上角标记选中。
 *
 * ### 为什么必须是缩略图
 * 上一版每行只有一个类型图标 + 文件名。「从资源柜发张图」时用户只能靠文件名猜
 * 哪张是哪张 —— 相册从不要求你在看不到图的情况下选图。多选一条消息可以混着发，
 * 所以这里不是「只有图片才进网格」：格子对每一类都成立，只是画的东西不同。
 */
@Composable
private fun PickerTile(
    entity: FileEntity,
    iconPack: IconPack,
    checked: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val media = entity.isImage || FileUtils.isVideoFile(entity.name)
    Column(modifier = Modifier.fillMaxWidth().clip(AppShapes.inner).clickable(onClick = onClick)) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(AppShapes.inner)
                    .background(scheme.surfaceVariant.copy(alpha = if (media) 0.35f else 0.5f)),
            contentAlignment = Alignment.Center,
        ) {
            if (media) {
                FileThumbnail(
                    fileEntity = entity,
                    // 与文件库 3~4 列同一档：解码结果能互相命中同一份内存缓存
                    size = thumbnailSizeFor(PICKER_COLUMNS),
                    crossfade = false,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = fileKindIcon(entity.name, iconPack),
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(30.dp),
                )
            }
            if (checked) {
                // 选中：整格描边 + 右上角对勾。
                // 只改底色不够 —— 缩略图本身颜色就很杂，压一层浅色根本看不出来选中了。
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .border(2.dp, scheme.primary, AppShapes.inner),
                )
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(PjmSpacing.Hair)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(scheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = iconPack.actionCheck,
                        contentDescription = null,
                        tint = scheme.onPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        // 图片不显示文件名：相册导出的名字基本是日期/序号（IMG_20261213_…），
        // 对「选哪张图」没有任何帮助，反而把缩略图挤小、让格子高低不齐。
        // 文档/压缩包等仍然显示名字 —— 它们只能靠名字区分。
        if (!entity.isImage) {
            Text(
                text = FileUtils.normalizedDisplayName(entity),
                style = MaterialTheme.typography.labelSmall,
                color = if (checked) scheme.primary else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = PjmSpacing.Micro, vertical = PjmSpacing.Micro),
            )
        }
    }
}

/** 分类名 → 中文标签；认不出来的分类原样显示（别让用户看不到自己那个分类） */
@Composable
private fun categoryLabel(category: String): String =
    when (category) {
        CabinetManager.CAT_IMAGES -> stringResource(R.string.cat_short_images)
        CabinetManager.CAT_VIDEOS -> stringResource(R.string.cat_short_videos)
        CabinetManager.CAT_AUDIOS -> stringResource(R.string.cat_short_audios)
        CabinetManager.CAT_TEXTS -> stringResource(R.string.cat_short_texts)
        CabinetManager.CAT_OTHERS -> stringResource(R.string.cat_short_others)
        CabinetManager.CAT_PJM -> stringResource(R.string.cat_short_pjm)
        CabinetManager.CAT_BILI_VIDEOS -> stringResource(R.string.cat_short_bili_videos)
        else -> category
    }

/** 选择器里「全部」这个伪分类：库里没有它，只作为筛选条件 */
private const val PICKER_ALL = "__all__"

/** 距离列表末尾还有几条时开始取下一页 */
private const val PREFETCH_DISTANCE = 8

/** 缩略图网格的列数：3 列是「一屏扫得完」与「格子还看得清」的折中 */
private const val PICKER_COLUMNS = 3

/** 每页条数：60 条大约两屏，取一次的开销与滚动体验都比较稳 */
private const val PAGE_SIZE = 60

/** 选择器的界面状态 */
internal data class CabinetPickerState(
    val categories: List<String> = listOf(PICKER_ALL),
    val category: String = PICKER_ALL,
    val query: String = "",
    val items: List<FileEntity> = emptyList(),
    val loading: Boolean = false,
    val hasMore: Boolean = false,
)

/**
 * 选择器的数据层：键集分页 + 分类筛选 + 搜索。
 *
 * 游标是**最后一条的 id** 而不是 offset：`OFFSET n` 要逐条跳过 n 行，
 * 滑到第 5000 条时一次查询要白扫 5000 行；键集游标配 `(category, id)` 索引，
 * 每页都是常数开销。
 */
@HiltViewModel
internal class CabinetPickerViewModel
    @Inject
    constructor(
        private val repository: FileRepository,
    ) : ViewModel() {
        private val _state = MutableStateFlow(CabinetPickerState())
        val state: StateFlow<CabinetPickerState> = _state.asStateFlow()

        /** 当前页最后一行的 id；0 = 还没取过 */
        private var cursor = 0L

        /** 换分类/改搜索词时递增，用来丢弃在途结果 */
        private var requestSeq = 0

        init {
            viewModelScope.launch {
                val categories =
                    withContext(Dispatchers.IO) {
                        runCatching { repository.getDistinctCategories() }.getOrDefault(emptyList())
                    }
                _state.update { it.copy(categories = listOf(PICKER_ALL) + categories) }
                reload()
            }
        }

        fun selectCategory(category: String) {
            if (_state.value.category == category) return
            _state.update { it.copy(category = category) }
            reload()
        }

        fun setQuery(query: String) {
            if (_state.value.query == query) return
            _state.update { it.copy(query = query) }
            reload()
        }

        /** 重新从第一页开始（换分类、改搜索词） */
        private fun reload() {
            cursor = 0L
            requestSeq++
            _state.update { it.copy(items = emptyList(), hasMore = false, loading = false) }
            loadMore()
        }

        fun loadMore() {
            val snapshot = _state.value
            if (snapshot.loading) return
            if (snapshot.items.isNotEmpty() && !snapshot.hasMore) return
            val seq = requestSeq
            _state.update { it.copy(loading = true) }
            viewModelScope.launch {
                // 一条查询覆盖三种情况：全部（分类传空串）、某分类、加名称过滤。
                // 分开写三条各有各的游标，迟早出现「切分类后翻页翻错位置」。
                val page =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            repository.getFilesByQueryPage(
                                category = snapshot.category.takeIf { it != PICKER_ALL }.orEmpty(),
                                nameFilter = snapshot.query.trim(),
                                afterId = cursor,
                                limit = PAGE_SIZE,
                            )
                        }.getOrDefault(emptyList())
                    }
                // 期间用户换了分类或改了搜索词：这一页作废
                if (seq != requestSeq) return@launch
                if (page.isNotEmpty()) cursor = page.last().id
                _state.update {
                    it.copy(
                        items = it.items + page,
                        loading = false,
                        hasMore = page.size >= PAGE_SIZE,
                    )
                }
            }
        }
    }
