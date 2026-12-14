package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.CircleCheck
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.theme.PjmMotion
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.fileIconForExtension
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

/** 按下时的缩放：只缩 3%，多了会像整格在抖 */
private const val PRESS_SCALE = 0.97f

/**
 * 资源柜中的单个文件卡片。
 *
 * 相册网格（imageOnly）不套 [Card]/[Surface]：Material 卡片每一格都要额外画一层阴影
 * 与圆角裁剪，快速滑动时一屏十几格同时绘制会明显掉帧。网格里只保留
 * 「一层圆角底色 + 缩略图」，列表模式才用完整卡片。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileCard(
    fileEntity: FileEntity,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    showThumbnail: Boolean = true,
    imageOnly: Boolean = false,
    gridSpanCount: Int = 2,
) {
    val iconPack = rememberIconPack()

    val icon = remember(fileEntity.extension, iconPack) { fileIconForExtension(fileEntity.extension, iconPack) }

    // 按下时轻微缩小：点文件到查看器打开之间有解码/加载的空档，
    // 没有按压反馈时这几十毫秒会被感知成「点了没反应」。
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by
        animateFloatAsState(
            targetValue = if (pressed) PRESS_SCALE else 1f,
            animationSpec = PjmMotion.expressive(),
            label = "file-card-press",
        )
    val pressModifier =
        Modifier.graphicsLayer {
            scaleX = pressScale
            scaleY = pressScale
        }

    if (imageOnly) {
        // 格子越小圆角越小：6 列时一格才 50dp 上下，用 12dp 圆角看着就是个圆
        val shape =
            RoundedCornerShape(
                when {
                    gridSpanCount >= 5 -> 4.dp
                    gridSpanCount >= 3 -> 8.dp
                    else -> 12.dp
                },
            )
        val selectionBorder =
            if (isSelected) {
                Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
            } else {
                Modifier
            }
        Box(
            modifier =
                modifier
                    .fillMaxWidth()
                    .then(pressModifier)
                    .clip(shape)
                    // 网格统一用主题实色底：有封面就铺满，没有就露出下面同色底的图标，
                    // 避免壁纸透上来把音频、文本格冲成半透明。
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .then(selectionBorder)
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        onClick = onClick,
                        onLongClick = onLongClick,
                    )
                    // 缩略图与图标的 contentDescription 都置空，避免逐格重复播报；
                    // 由根 Box 提供完整描述，选中态交给 selected 语义表达。
                    .semantics {
                        contentDescription = FileUtils.normalizedDisplayName(fileEntity)
                        role = Role.Button
                        selected = isSelected
                    },
            contentAlignment = Alignment.Center,
        ) {
            // 非图片/视频没有缩略图，用类型图标兜底（图标一直有，缩略图加载后覆盖在上面）
            if (!fileEntity.isImage && !FileUtils.isVideoFile(fileEntity.name)) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(if (gridSpanCount >= 6) 24.dp else 40.dp),
                )
            }
            if (showThumbnail) {
                FileThumbnail(
                    fileEntity = fileEntity,
                    size = thumbnailSizeFor(gridSpanCount),
                    crossfade = false, // 相册滚动时逐张淡入会持续触发动画，明显掉帧
                    // 必须裁剪填充：Fit 会在两侧/上下留出底色，看起来就是一圈浅灰色
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (isSelected) {
                Icon(
                    imageVector = Lucide.CircleCheck,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(PjmSpacing.Small)
                            .size(24.dp),
                )
            }
        }
        return
    }

    Card(
        modifier =
            modifier
                .fillMaxWidth()
                .then(pressModifier)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (gridSpanCount >= 6) 0.dp else 1.dp),
        // 选中态只用一圈描边，不叠加浅色底块，避免外层卡片与内层色块两层视觉打架。
        border =
            if (isSelected) {
                androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
            } else {
                null
            },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier.padding(PjmSpacing.Normal),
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
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(32.dp),
                    )
                }
                if (showThumbnail) {
                    FileThumbnail(
                        fileEntity = fileEntity,
                        size = 256,
                        crossfade = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (isSelected) {
                    Icon(
                        imageVector = Lucide.CircleCheck,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(PjmSpacing.ScreenGutter))
            Column(modifier = Modifier.weight(1f)) {
                // 列表里必须能看见文件名：只给日期和大小根本认不出是哪个文件
                Text(
                    text = FileUtils.normalizedDisplayName(fileEntity),
                    // 列表模式的文件名要一眼能读：再放大 0.2 倍（16sp → 19sp）
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 19.sp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Unspecified,
                )
                Text(
                    // 图片的标题本身就是入库时间，小字只放大小，别再把时间重复一遍
                    text =
                        if (fileEntity.isImage) {
                            FileUtils.formatFileSize(fileEntity.size)
                        } else {
                            FileUtils.formatFileTime(fileEntity.lastModified) + " · " + FileUtils.formatFileSize(fileEntity.size)
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isSelected) {
                PjmCheckbox(checked = true, onCheckedChange = { onClick() })
            }
        }
    }
}
