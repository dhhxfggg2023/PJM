package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke

/**
 * 「模型正在思考」的三点动画（自绘，不引第三方动效库）。
 *
 * 为什么自己画：项目里所有动效都是自绘的（进度条、页面滑入），
 * 混一个第三方动效库进来会带来一整套新的风格与体积。
 */
@Composable
internal fun ThinkingBubble() {
    val transition = rememberInfiniteTransition(label = "chat-thinking")
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.widthIn(min = 52.dp),
            shape =
                RoundedCornerShape(
                    topStart = AppShapes.bubbleTail,
                    topEnd = AppShapes.bubble,
                    bottomEnd = AppShapes.bubble,
                    bottomStart = AppShapes.bubble,
                ),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
            border = androidx.compose.foundation.BorderStroke(PjmStroke.Hairline, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.CardPadding),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Hair),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { index ->
                    val alpha by transition.animateFloat(
                        initialValue = 0.25f,
                        targetValue = 1f,
                        animationSpec =
                            infiniteRepeatable(
                                // 三个点错开相位：一起呼吸会像整体在闪，不像依次跳动
                                animation = tween(durationMillis = 600, delayMillis = index * 200),
                                repeatMode = RepeatMode.Reverse,
                            ),
                        label = "dot-$index",
                    )
                    Box(
                        modifier =
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)),
                    )
                }
            }
        }
    }
}

/**
 * 一轮结束后的中性说明（不是错误）。
 *
 * 「只想到一半」「工具轮次用尽」都要告诉用户，但它们是**结局说明**而非失败，
 * 所以画成次要文字色的一行小字，与红色的错误卡明确区分开。
 * 背景必须实例化：聊天页上面压着用户自定义壁纸，半透明会让字重新糊进图里。
 */
@Composable
internal fun EndNoteRow(note: String) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .background(scheme.surfaceVariant)
                .padding(horizontal = PjmSpacing.CardPadding, vertical = PjmSpacing.Small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = note,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

/**
 * 出错行：图标 + 原因。失败与「不可用」分开表达（见 ChatViewModel 的注释）。
 *
 * ### 底色必须够实
 * 用 `errorContainer @ 0.55` 不行：半透明压到页面底上，浅色主题里
 * 混合后是接近白的中粉，而文字用的是 `onErrorContainer`（#410002 近黑）——
 * 单看对比度够，但整块行**与背景的分离度**只有约 1.3:1，
 * 用户看到的是一行「飘在页面上的红字」，认不出这是一张错误卡。
 * 所以用实体 `errorContainer` + 一圈错误色描边：卡片边界明确，
 * 而且文字与底色是 Material 配好的一对，明暗两套都达标。
 *
 * ### 为什么带一个「重试」
 * 网络抖动、限流、网关抽风这类失败是**瞬时**的 —— 用户被迫把整段问题重打一遍，
 * 而打错字、换措辞都可能改变结果。
 * 一个按钮就能重发上一条消息，成本极低、感知极强。
 */
@Composable
internal fun ErrorRow(
    error: String,
    iconPack: IconPack,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .background(scheme.errorContainer)
                .then(
                    Modifier.border(
                        width = PjmStroke.Regular,
                        color = scheme.error.copy(alpha = 0.35f),
                        shape = AppShapes.inner,
                    ),
                ).padding(horizontal = PjmSpacing.CardPadding, vertical = PjmSpacing.CardGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = iconPack.stateWarning,
            contentDescription = null,
            tint = scheme.onErrorContainer,
            modifier = Modifier.size(PjmIconSize.Button),
        )
        Spacer(Modifier.width(PjmSpacing.Small))
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onErrorContainer,
            modifier = Modifier.weight(1f),
        )
        if (retryLabel != null && onRetry != null) {
            Spacer(Modifier.width(PjmSpacing.Small))
            TextActionButton(
                text = retryLabel,
                onClick = onRetry,
                // 错误卡的底是 errorContainer，前景色必须跟着换 ——
                // 用主题主色压在上面，对比度不够（浅色主题约 2.6:1）。
                contentColor = scheme.onErrorContainer,
            )
        }
    }
}
