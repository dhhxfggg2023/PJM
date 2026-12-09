package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.viewmodel.CabinetImagePickerViewModel
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 资源柜选图弹窗：逐页加载图片，点一张即回传并关闭。
 *
 * 图片字节始终不进内存 —— 网格里只有轻量实体，缩略图由 [FileThumbnail]
 * 交给 Coil 按可见尺寸采样解码。滚动到底自动取下一页，没有页数上限。
 */
@Composable
fun CabinetImagePickerDialog(
    iconPack: IconPack,
    onPick: (FileEntity) -> Unit,
    onDismiss: () -> Unit,
    viewModel: CabinetImagePickerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()

    // 滚到最后几项时触发下一页。用 distinctUntilChanged 避免同一位置反复触发。
    LaunchedEffect(gridState) {
        val nearEndFlow =
            snapshotFlow {
                val info = gridState.layoutInfo
                val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                last >= info.totalItemsCount - PREFETCH_THRESHOLD
            }
        nearEndFlow
            .distinctUntilChanged()
            .collect { nearEnd -> if (nearEnd) viewModel.loadMore() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth(0.92f)
                    .height(560.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                // 标题行：图标 + 文案 + 关闭按钮
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Icon(
                        imageVector = iconPack.catImages,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        text = stringResource(R.string.chat_pick_from_cabinet),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    PjmIconButton(
                        icon = iconPack.actionClose,
                        contentDescription = stringResource(R.string.chat_image_remove),
                        onClick = onDismiss,
                    )
                }
                Spacer(Modifier.height(8.dp))

                Box(modifier = Modifier.fillMaxSize()) {
                    when {
                        state.images.isEmpty() && !state.loading -> {
                            Text(
                                text = stringResource(R.string.chat_cabinet_image_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(GRID_COLUMNS),
                                state = gridState,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(
                                    count = state.images.size,
                                    key = { index -> state.images[index].id },
                                ) { index ->
                                    val entity = state.images[index]
                                    ImageCell(
                                        entity = entity,
                                        onClick = { onPick(entity) },
                                    )
                                }
                                // 底部状态：加载中转圈 / 已到底提示
                                item(span = { GridItemSpan(GRID_COLUMNS) }) {
                                    LoadMoreFooter(loading = state.loading, endReached = state.endReached)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageCell(
    entity: FileEntity,
    onClick: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick),
    ) {
        FileThumbnail(
            fileEntity = entity,
            size = thumbnailSizeFor(GRID_COLUMNS),
            crossfade = false,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(10.dp)),
        )
        Text(
            text = entity.name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun LoadMoreFooter(
    loading: Boolean,
    endReached: Boolean,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            loading -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            endReached ->
                Text(
                    text = stringResource(R.string.chat_cabinet_image_end),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
    }
}

private const val GRID_COLUMNS = 4
private const val PREFETCH_THRESHOLD = 8
