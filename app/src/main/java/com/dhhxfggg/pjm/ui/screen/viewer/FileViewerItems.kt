package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.ui.component.FileCard
import com.dhhxfggg.pjm.ui.component.SelectableFileCard
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 资源柜列表/网格里的单个条目。
 *
 * 这些组件只负责「一个条目长什么样、点了算哪个语义」，
 * 选中集合、多选模式切换等状态仍由 [FileViewerScreen] 持有并注入。
 *
 * 按日期分组的表头。
 *
 * @param date 已格式化的日期文本
 */
@Composable
internal fun DateHeader(date: String) {
    Text(
        text = date,
        modifier =
            Modifier
                .padding(vertical = PjmSpacing.Normal, horizontal = PjmSpacing.Hair)
                .fillMaxWidth(),
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
    )
}

/**
 * 网格模式下的一格：多选态用可勾选卡片，普通态用文件卡片。
 *
 * @param isSelected 是否已被勾选（仅多选态可见）
 * @param isBatchMode 是否处于多选模式
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FileViewerGridCell(
    entity: FileEntity,
    isSelected: Boolean,
    isBatchMode: Boolean,
    gridSpanCount: Int,
    onClick: (FileEntity) -> Unit,
    onLongClick: (FileEntity) -> Unit,
) {
    if (isBatchMode) {
        SelectableFileCard(
            fileEntity = entity,
            isSelected = isSelected,
            imageOnly = true,
            gridSpanCount = gridSpanCount,
            onClick = { onClick(entity) },
            modifier = Modifier.aspectRatio(1f),
        )
    } else {
        FileCard(
            fileEntity = entity,
            imageOnly = true,
            gridSpanCount = gridSpanCount,
            onClick = { onClick(entity) },
            isSelected = false,
            modifier = Modifier.aspectRatio(1f),
            // 长按 = 选中并进入多选；重命名移到多选工具条上的按钮
            onLongClick = { onLongClick(entity) },
        )
    }
}

/**
 * 列表模式下的单个条目。
 *
 * @param isSelected 是否已被勾选
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FileViewerListCell(
    entity: FileEntity,
    isSelected: Boolean,
    onClick: (FileEntity) -> Unit,
    onLongClick: (FileEntity) -> Unit,
) {
    FileCard(
        fileEntity = entity,
        isSelected = isSelected,
        onLongClick = { onLongClick(entity) },
        onClick = { onClick(entity) },
    )
}
