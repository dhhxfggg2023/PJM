package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel

/**
 * 首屏示例问题。
 *
 * ### 为什么不是「居中一个大图标 + 几句话」
 * 聊天页首屏的空白本来是最显眼的位置。上一版把图标和标题居中摆在正中、
 * 示例均匀铺开，看起来像一张「还没有内容」的占位页 —— 用户读完标题就卡住，
 * 不知道该干什么，也不会意识到那几条是**可以点的**。
 *
 * 现在改成：顶部一段引导（图标 + 标题 + 一句说明「点一条填进输入框」），
 * 下面三条示例做成**带箭头的行卡片**，一眼看出是可点的入口。
 * 下方用 weight 把内容顶到偏上位置，而不是整块居中 ——
 * 居中会让它和底部输入框之间留出一大段死白。
 */
@Composable
internal fun EmptyChatPrompts(
    iconPack: IconPack,
    onPick: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        Box(
            modifier =
                Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.secondaryContainer,
                            ),
                        ),
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = iconPack.stateSparkle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.chat_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.chat_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        ChatViewModel.SAMPLE_PROMPTS.forEach { prompt ->
            Surface(
                shape = AppShapes.inner,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clickable { onPick(prompt) },
            ) {
                Row(
                    modifier = Modifier.padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = iconPack.actionChevron,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

/** 「回到底部」按钮 */
@Composable
internal fun ScrollToBottomButton(
    iconPack: IconPack,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = AppShapes.pill,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f),
        border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        PjmIconButton(
            icon = iconPack.actionChevronDown,
            contentDescription = stringResource(R.string.chat_scroll_to_bottom),
            onClick = onClick,
        )
    }
}

/**
 * 底部输入条。
 *
 * 发送按钮用图标按钮而不是带文字的按钮：聊天页里输入框占满整行，
 * 再加一个「发送」文字按钮会把输入区挤窄。
 *
 * ### 生成中换成「停止」
 * 生成时发送按钮变成停止按钮 —— 用户在等一个可能很长的回答，
 * 必须能打断。取消链路是通的：取消协程会一路传到
 * provider 的 `continuation.invokeOnCancellation`，那里断掉 SSE 连接。
 */
@Composable
internal fun ChatInputBar(
    enabled: Boolean,
    busy: Boolean,
    text: String,
    onTextChange: (String) -> Unit,
    iconPack: IconPack,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val canSend = enabled && text.isNotBlank()
    // 在组合期取好：drawBehind 的 lambda 不在组合作用域里，读不到 MaterialTheme。
    val dividerColor = MaterialTheme.colorScheme.outlineVariant

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                // 输入条整行铺实体底色。
                //
                // 只把输入框本身改成不透明是不够的：发送/停止按钮是**纯图标**、
                // 没有底色，它右边那片区域直接压着用户的自定义壁纸。
                // 深色主题下图标是近白色，壁纸是浅色照片时按钮就看不见了。
                // 整行铺底之后，这一条区域与页面内容的对比关系是确定的。
                .background(MaterialTheme.colorScheme.surface)
                // 上边一条细分隔线：铺了实体底之后，它和消息列表之间会变成
                // 一条没有边界的色带，分隔线把「输入区」和「内容区」分开。
                .drawBehind {
                    val strokeWidth = 1.dp.toPx()
                    drawLine(
                        color = dividerColor,
                        start = Offset(0f, strokeWidth / 2f),
                        end = Offset(size.width, strokeWidth / 2f),
                        strokeWidth = strokeWidth,
                    )
                }
                // 只在这一处加 imePadding：键盘弹起时输入条上移。
                // 消息列表不需要 —— 它在输入条上方，随输入条一起被顶上去。
                .imePadding()
                .padding(horizontal = PjmSpacing.ScreenGutter, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        PjmTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier.weight(1f),
            placeholder = stringResource(R.string.chat_input_hint),
            enabled = enabled,
            singleLine = false,
            maxLines = 4,
        )
        Spacer(Modifier.width(8.dp))
        if (busy) {
            PjmIconButton(
                icon = iconPack.actionStop,
                contentDescription = stringResource(R.string.chat_stop),
                onClick = onStop,
            )
        } else {
            PjmIconButton(
                icon = iconPack.actionSend,
                contentDescription = stringResource(R.string.chat_send),
                enabled = canSend,
                onClick = {
                    val payload = text.trim()
                    if (payload.isNotEmpty()) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTextChange("")
                        onSend(payload)
                    }
                },
            )
        }
    }
}
