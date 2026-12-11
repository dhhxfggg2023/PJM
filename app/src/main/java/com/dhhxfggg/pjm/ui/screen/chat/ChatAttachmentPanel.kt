package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke

/**
 * 附件来源面板：贴在输入卡**正上方**，从卡片里长出来。
 *
 * ### 为什么不用 DropdownMenu
 * 它是「浮在锚点旁边的小菜单」，而锚点是一张占了整行的输入卡 ——
 * 菜单会被摆到屏幕某个角落、带着缩放动画出现，看起来像从别处飞过来。
 * 用户的评价是「点一下子菜单怎么飞起来了」，这不是调位置能解决的：
 * 那张卡是输入区，它的附属操作应该**在输入区内部展开**，而不是另开一层浮层。
 *
 * 所以这里用 `expandVertically(expandFrom = Bottom)` + 淡入：面板从输入卡上沿
 * 把内容顶出来，收起时缩回去。动画参数取自 [com.dhhxfggg.pjm.ui.theme.PjmMotion]，
 * 与底栏胶囊、卡片描边是同一套节奏。
 *
 * ### 为什么是这三个入口
 * 三个入口对应三种**完全不同的存储语义**，不是三种界面：
 *  - 相册：图片复制一份进聊天私有目录（相册 URI 出了这个进程就失效）；
 *  - 文件：系统选择器里的文档，同样复制一份（AI 能读的那些类型）；
 *  - 资源柜：**一个字节都不复制**，只记库内路径，点开就是库里的那份。
 * 只给用户一个「加附件」而不区分来源的话，用户永远不知道自己发出去的东西
 * 会不会占双份空间、删聊天时会不会连库里的一起删掉。
 */
@Composable
internal fun ChatAttachmentPanel(
    visible: Boolean,
    iconPack: IconPack,
    onPickAlbum: () -> Unit,
    onPickFile: () -> Unit,
    onPickCabinet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        // 上下用不同的时长：展开慢一点（要看清楚多了什么），收起快一点（别挡着下一步）
        enter =
            expandVertically(
                animationSpec = tween(durationMillis = 220),
                expandFrom = Alignment.Bottom,
            ) + fadeIn(animationSpec = tween(durationMillis = 180)),
        exit =
            shrinkVertically(
                animationSpec = tween(durationMillis = 160),
                shrinkTowards = Alignment.Bottom,
            ) + fadeOut(animationSpec = tween(durationMillis = 120)),
        modifier = modifier,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(bottom = PjmSpacing.Small),
            shape = AppShapes.card,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(PjmStroke.Hairline, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(PjmSpacing.CardPadding)) {
                Text(
                    text = stringResource(R.string.chat_attachment_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = PjmSpacing.Small),
                    horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                ) {
                    AttachmentOption(
                        icon = {
                            Icon(
                                imageVector = iconPack.catImages,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(PjmIconSize.Card),
                            )
                        },
                        label = stringResource(R.string.chat_pick_from_album),
                        onClick = onPickAlbum,
                        modifier = Modifier.weight(1f),
                    )
                    AttachmentOption(
                        icon = {
                            Icon(
                                imageVector = iconPack.catTexts,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(PjmIconSize.Card),
                            )
                        },
                        label = stringResource(R.string.chat_pick_file),
                        onClick = onPickFile,
                        modifier = Modifier.weight(1f),
                    )
                    AttachmentOption(
                        icon = {
                            Icon(
                                imageVector = iconPack.catOthers,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(PjmIconSize.Card),
                            )
                        },
                        label = stringResource(R.string.chat_pick_from_cabinet),
                        onClick = onPickCabinet,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** 面板里的一项：图标在上、文字在下，整块可点 */
@Composable
private fun AttachmentOption(
    icon: @Composable () -> Unit,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(74.dp),
        shape = RoundedCornerShape(AppShapes.bubble),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        onClick = onClick,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                icon()
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = PjmSpacing.Hair),
                )
            }
        }
    }
}
