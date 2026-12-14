package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.fileIconForExtension
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

/**
 * 可多选的文件卡片，用于批量操作场景。
 *
 * 与 [FileCard] 保持同一套缩略图与图标兜底逻辑，只额外增加选中态与勾选语义。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SelectableFileCard(
    fileEntity: FileEntity,
    isSelected: Boolean,
    onClick: () -> Unit,
    // lint ModifierParameter 要求 modifier 是第一个可选参数；
    // 调用方均使用具名参数，调整顺序不影响调用。
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)? = null,
    imageOnly: Boolean = false,
    gridSpanCount: Int = 2,
) {
    val iconPack = rememberIconPack()

    val elevation by animateDpAsState(
        targetValue = if (isSelected) 4.dp else 1.dp,
        label = "elevation",
    )
    val strokeWidth by animateDpAsState(
        targetValue = if (isSelected) 2.dp else 0.dp,
        label = "stroke_width",
    )
    val icon = remember(fileEntity.extension, iconPack) { fileIconForExtension(fileEntity.extension, iconPack) }

    Card(
        modifier =
            modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongPress,
                ),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation),
        border =
            if (isSelected) {
                BorderStroke(strokeWidth, MaterialTheme.colorScheme.primary)
            } else {
                null
            },
        colors =
            CardDefaults.cardColors(
                containerColor =
                    MaterialTheme.colorScheme.surface,
            ),
    ) {
        if (imageOnly) {
            // 缩略图与兜底图标的 contentDescription 都置空，避免逐格重复播报；
            // 由根 Box 提供完整描述，选中态交给 selected 语义表达。
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .semantics {
                            contentDescription = FileUtils.normalizedDisplayName(fileEntity)
                            role = Role.Button
                            selected = isSelected
                        },
            ) {
                // 只有能出封面的类型才加载缩略图，其余直接显示类型图标：
                // 与 FileCard 的网格行为保持一致，也省掉一次无意义的图片请求。
                val hasCover = fileEntity.isImage || FileUtils.isVideoFile(fileEntity.name)
                if (hasCover) {
                    FileThumbnail(
                        fileEntity = fileEntity,
                        size = thumbnailSizeFor(gridSpanCount),
                        crossfade = false, // 相册滚动时逐张淡入会持续触发动画，明显掉帧
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(48.dp),
                            )
                        }
                    }
                }

                if (isSelected) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(PjmSpacing.Small)
                                .size(24.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Lucide.Check,
                            contentDescription = stringResource(R.string.cd_selected),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                // 网格模式不显示任何文字（时间或名字），把空间全部留给缩略图
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier =
                        Modifier
                            .padding(PjmSpacing.Normal)
                            .align(Alignment.CenterStart),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .size(64.dp)
                                .clip(MaterialTheme.shapes.small),
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                        }

                        FileThumbnail(
                            fileEntity = fileEntity,
                            size = 256,
                            crossfade = false,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    Spacer(modifier = Modifier.width(PjmSpacing.ScreenGutter))

                    Column(modifier = Modifier.weight(1f)) {
                        // 标题必须是文件名：只显示时间的话，一排卡片根本分不清哪个是哪个
                        Text(
                            text = FileUtils.normalizedDisplayName(fileEntity),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(PjmSpacing.Hair))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = FileUtils.formatFileSize(fileEntity.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (isSelected) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(PjmSpacing.Small)
                                .size(24.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Lucide.Check,
                            contentDescription = stringResource(R.string.cd_selected),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}
