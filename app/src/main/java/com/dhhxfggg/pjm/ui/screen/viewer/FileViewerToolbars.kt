package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.CheckCheck
import com.composables.icons.lucide.Download
import com.composables.icons.lucide.LayoutGrid
import com.composables.icons.lucide.LayoutList
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pencil
import com.composables.icons.lucide.Square
import com.composables.icons.lucide.X
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.FileListItem

/**
 * 文件库顶栏：普通态显示标题与视图切换，多选态变成批量操作工具条。
 *
 * 状态仍由 [FileViewerScreen] 持有，这里只做呈现与回调转发；全选判定所需的
 * 列表在这个 composable 内部按 [items] 重算，避免把相同派生逻辑重复写两遍。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileViewerTopBar(
    categoryDisplayName: String,
    sizeRangeLabel: String?,
    isBatchMode: Boolean,
    selectedCount: Int,
    items: List<FileListItem>,
    singleSelectedFile: FileEntity?,
    showExportAction: Boolean,
    showClearSizeFilter: Boolean,
    isGridView: Boolean,
    iconPack: IconPack,
    onBack: () -> Unit,
    onExitBatchMode: () -> Unit,
    onSelectAll: (List<FileEntity>) -> Unit,
    onRename: (FileEntity) -> Unit,
    onShare: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onClearSizeFilter: () -> Unit,
    onToggleViewMode: () -> Unit,
) {
    CenterAlignedTopAppBar(
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    when {
                        isBatchMode -> stringResource(R.string.title_batch_mode)
                        sizeRangeLabel != null ->
                            stringResource(R.string.size_filter_title, categoryDisplayName, sizeRangeLabel)
                        else -> categoryDisplayName
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (isBatchMode) {
                    Text(
                        text = stringResource(R.string.label_selected_count, selectedCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        navigationIcon = {
            // 返回/退出多选是顶栏图标按钮，统一走 PjmIconButton（命中区 48dp 由组件负责）。
            PjmIconButton(
                icon = if (isBatchMode) Lucide.X else Lucide.ArrowLeft,
                contentDescription = stringResource(if (isBatchMode) R.string.action_close else R.string.action_back),
                onClick = { if (isBatchMode) onExitBatchMode() else onBack() },
            )
        },
        actions = {
            if (isBatchMode) {
                val allFilteredFiles =
                    remember(items) {
                        items
                            .asSequence()
                            .filterIsInstance<FileListItem.FileItem>()
                            .map { it.entity }
                            .toList()
                    }
                val isAllSelected = (selectedCount == allFilteredFiles.size) && allFilteredFiles.isNotEmpty()
                PjmIconButton(
                    icon = if (isAllSelected) Lucide.Square else Lucide.CheckCheck,
                    contentDescription = stringResource(R.string.action_select_all),
                    onClick = {
                        if (isAllSelected) {
                            onExitBatchMode()
                        } else {
                            onSelectAll(allFilteredFiles)
                        }
                    },
                )
                Spacer(Modifier.width(PjmSpacing.Tight))

                // 重命名只对「单选 + 非图片」出现：图片显示名固定是入库时间，改了也没意义。
                // selectedFiles 会跨进程重建，而列表重新发流时会短暂为空；
                // 调用方用 singleOrNull 兜住，这里只判断非空。
                if (singleSelectedFile != null && !singleSelectedFile.isImage) {
                    PjmIconButton(
                        icon = Lucide.Pencil,
                        contentDescription = stringResource(R.string.action_rename),
                        onClick = { onRename(singleSelectedFile) },
                    )
                    Spacer(Modifier.width(PjmSpacing.Tight))
                }

                PjmIconButton(
                    icon = iconPack.actionShare,
                    contentDescription = stringResource(R.string.action_share),
                    onClick = onShare,
                )
                Spacer(Modifier.width(PjmSpacing.Tight))

                if (showExportAction) {
                    PjmIconButton(
                        icon = Lucide.Download,
                        contentDescription = stringResource(R.string.action_export_to_gallery),
                        onClick = onExport,
                    )
                    Spacer(Modifier.width(PjmSpacing.Tight))
                }

                PjmIconButton(
                    icon = iconPack.actionDelete,
                    contentDescription = stringResource(R.string.action_delete),
                    danger = true,
                    onClick = onDelete,
                )
            } else {
                // 带大小筛选进来时给一个「清除筛选」：清掉后就是普通的整个分类列表，
                // 不用退回去再重新进一次文件库。
                if (showClearSizeFilter) {
                    PjmIconButton(
                        icon = Lucide.X,
                        contentDescription = stringResource(R.string.size_filter_clear),
                        onClick = onClearSizeFilter,
                    )
                    Spacer(Modifier.width(PjmSpacing.Tight))
                }
                PjmIconButton(
                    icon = if (isGridView) Lucide.LayoutList else Lucide.LayoutGrid,
                    contentDescription =
                        stringResource(
                            if (isGridView) {
                                R.string.cd_switch_to_list
                            } else {
                                R.string.cd_switch_to_grid
                            },
                        ),
                    onClick = onToggleViewMode,
                )
                // 多选统一由长按进入，不再额外放一个重复的按钮
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
    )
}
