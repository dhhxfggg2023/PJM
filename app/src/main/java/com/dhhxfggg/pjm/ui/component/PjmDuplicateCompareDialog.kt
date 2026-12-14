package com.dhhxfggg.pjm.ui.component

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.DuplicateGroup
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * PJM 重复内容对比确认弹窗（归一化 UI）。
 *
 * 查重结果的最后一道确认，要点：
 * 1. 每个重复组并排展示组内图片（每行最多两张，左右对比），
 *    让用户亲眼确认两张图是否真的相同或相似，再决定删除。
 * 2. 组内多张（≥3）时依次两两成行展示（第 1、2 张一行，第 3、4 张一行…），
 *    一行超过两张会看不清，故每行固定两张。
 * 3. 每张图独立 Checkbox：勾选 = 删除；默认勾选 [DuplicateGroup.recommendedDelete]
 *    （推荐保留的分辨率最高/最早导入的原图默认不勾选）。
 * 4. 顶部"已选 N / 总数 M" + 组间分隔标题（第 N 组 · M 张）。
 * 5. 确认按钮"删除选中 (N)"，未勾选任何文件时禁用。
 *
 * @param groups 查重分组结果（非空）
 * @param onDismiss 关闭弹窗
 * @param onConfirm 用户确认删除，回调参数为【勾选要删除】的文件列表
 */
@Composable
fun PjmDuplicateCompareDialog(
    groups: List<DuplicateGroup>,
    onDismiss: () -> Unit,
    onConfirm: (List<FileEntity>) -> Unit,
) {
    // 勾选状态：默认勾选各组推荐删除的文件
    val selected =
        remember(groups) {
            mutableStateListOf<FileEntity>().apply {
                groups.forEach { g ->
                    g.recommendedDelete.forEach { path ->
                        g.members.firstOrNull { it.relativePath == path }?.let { add(it) }
                    }
                }
            }
        }
    val allMembers = remember(groups) { groups.flatMap { it.members } }
    // 「全选」只作用于**推荐删除项**（每组留一个原件）。
    // 若把全部成员都塞进 selected：点一次「全选 → 确认」等于把每一组的
    // 所有副本连原件一起删掉，重复清理变成了整组抹除（#169）。
    val recommendedMembers =
        remember(groups) {
            groups.flatMap { g ->
                g.recommendedDelete.mapNotNull { path ->
                    g.members.firstOrNull { it.relativePath == path }
                }
            }
        }
    // 勾选判定用相对路径集合做到 O(1)：全选后列表可达上万项，线性扫描会拖垮滚动。
    val selectedPaths by remember { derivedStateOf { selected.mapTo(HashSet()) { it.relativePath } } }
    val isAllSelected =
        recommendedMembers.isNotEmpty() && recommendedMembers.all { it.relativePath in selectedPaths }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Lucide.Brush, null, tint = MaterialTheme.colorScheme.error) },
        title = stringResource(R.string.dialog_title_clean_duplicates_confirm),
        confirmButton = {
            // 这是**二次确认删除**：用实心红的危险确认档，与淡红删除入口形成强度递进。
            DangerConfirmButton(
                text = stringResource(R.string.action_delete_selected, selected.size),
                enabled = selected.isNotEmpty(),
                onClick = { onConfirm(selected.toList()) },
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 已选统计 + 全选/取消全选
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.label_selected_count_total, selected.size, allMembers.size),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                // 全选/取消全选只是弹窗正文里的辅助开关，不参与「主/次并排」层级，
                // 因此用弱化的文字档，不抢删除确认按钮的视线。
                TextActionButton(
                    text = if (isAllSelected) stringResource(R.string.action_deselect_all) else stringResource(R.string.action_select_all),
                    onClick = {
                        if (isAllSelected) {
                            selected.clear()
                        } else {
                            // 只选**推荐删除**的成员（#169）：
                            // 若选中 allMembers（含每组推荐保留的那一个），
                            // 用户点「全选 → 确认」等于把每一组的所有副本（含原件）一起删掉，
                            // 重复文件清理变成「整组抹除」。
                            selected.clear()
                            selected.addAll(recommendedMembers)
                        }
                    },
                )
            }

            Text(
                text = stringResource(R.string.msg_duplicates_cleanup_info),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Small),
            )

            Spacer(Modifier.height(PjmSpacing.Hair))

            // 分组列表：每组标题 + 每行两张对比图
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Compact),
            ) {
                groups.forEachIndexed { groupIndex, group ->
                    item(key = "header_$groupIndex") {
                        GroupHeader(
                            index = groupIndex + 1,
                            count = group.members.size,
                            group = group,
                        )
                    }
                    // 每行两张：chunked(2)
                    group.members.chunked(2).forEachIndexed { rowIndex, rowItems ->
                        item(key = "group_${groupIndex}_row_$rowIndex") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Compact),
                            ) {
                                rowItems.forEach { entity ->
                                    Box(modifier = Modifier.weight(1f)) {
                                        CompareImageCard(
                                            entity = entity,
                                            isChecked = entity.relativePath in selectedPaths,
                                            isRecommendedDelete = entity.relativePath in group.recommendedDelete,
                                            onToggle = {
                                                val index = selected.indexOfFirst { it.relativePath == entity.relativePath }
                                                if (index >= 0) selected.removeAt(index) else selected.add(entity)
                                            },
                                        )
                                    }
                                }
                                // 单张补空占位，保持对齐
                                if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(PjmSpacing.Small))

            // 可回收空间
            val totalSize = remember(groups) { allMembers.sumOf { it.size } }
            Text(
                text = stringResource(R.string.label_reclaimable_space, FileUtils.formatFileSize(totalSize)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 组标题：第 N 组 · M 张 · 推荐保留项说明 */
@Composable
private fun GroupHeader(
    index: Int,
    count: Int,
    group: DuplicateGroup,
) {
    val keepName = group.members.firstOrNull()?.name ?: ""
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = PjmSpacing.Micro),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.label_duplicate_group, index, count),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Black,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(PjmSpacing.Small))
        Text(
            text = stringResource(R.string.label_recommended_keep, keepName),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    PjmDivider(modifier = Modifier.padding(top = PjmSpacing.Hair))
}

/**
 * 单张对比卡的磁盘派生信息（在 IO 线程算好后回填给组合层）。
 */
private data class CompareCardInfo(
    // 默认 false 而不是 true（#180）：首帧还没算出来，默认 true 会先按「文件存在」渲染一帧
    val exists: Boolean = false,
    val resolution: String? = null,
)

/**
 * 单张对比卡片：大缩略图 + 文件名 + 分辨率/大小 + 勾选框。
 * 点击卡片任意处切换勾选。被推荐保留的原图带「推荐保留」角标。
 */

@Composable
private fun CompareImageCard(
    entity: FileEntity,
    isChecked: Boolean,
    isRecommendedDelete: Boolean,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val file = remember(entity.relativePath) { CabinetManager.getFileFromEntity(context, entity) }
    // `file.exists()`（stat）与读图片头都是磁盘操作，写在组合体里会让每张卡片
    // 进入组合时都在主线程做一次 IO，因此在 IO 线程算一次后回填。
    val cardInfo by produceState(initialValue = CompareCardInfo(), entity.relativePath) {
        value =
            withContext(Dispatchers.IO) {
                val exists = file.exists()
                val resolution =
                    if (exists) {
                        try {
                            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(file.absolutePath, opts)
                            if (opts.outWidth > 0 && opts.outHeight > 0) "${opts.outWidth}×${opts.outHeight}" else null
                        } catch (_: Exception) {
                            null
                        }
                    } else {
                        null
                    }
                CompareCardInfo(exists = exists, resolution = resolution)
            }
    }
    val fileExists = cardInfo.exists
    val resolution = cardInfo.resolution

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .clickable(onClick = onToggle)
                .padding(PjmSpacing.Small),
    ) {
        // 大缩略图（固定高度，等比裁剪，便于并排对比）
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (fileExists) {
                AsyncImage(
                    model =
                        ImageRequest
                            .Builder(context)
                            .data(file.absolutePath)
                            .size(320, 240)
                            .crossfade(true)
                            .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(Lucide.Brush, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(PjmSpacing.Tight))

        // 文件名
        Text(
            entity.name,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        // 元信息行：分辨率 · 大小
        Text(
            buildString {
                if (resolution != null) append(resolution)
                append("  ·  ")
                append(FileUtils.formatFileSize(entity.size))
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(PjmSpacing.Hair))

        // 勾选 + 推荐保留标签
        Row(verticalAlignment = Alignment.CenterVertically) {
            PjmCheckbox(checked = isChecked, onCheckedChange = { onToggle() }, tone = CheckboxTone.Danger)
            Spacer(Modifier.width(PjmSpacing.Hair))
            Text(
                text =
                    if (isChecked) {
                        stringResource(R.string.action_delete_mark)
                    } else if (!isRecommendedDelete) {
                        stringResource(R.string.label_recommended_keep_short)
                    } else {
                        stringResource(R.string.action_keep)
                    },
                style = MaterialTheme.typography.labelSmall,
                color =
                    if (isChecked) {
                        MaterialTheme.colorScheme.error
                    } else if (!isRecommendedDelete) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
            Spacer(Modifier.weight(1f))
            // 右侧空白（保持卡片内文字对齐）
        }
    }
}
