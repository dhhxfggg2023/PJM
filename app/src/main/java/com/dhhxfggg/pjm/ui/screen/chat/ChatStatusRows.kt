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
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.chatSp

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
 * 出错行：图标 + 原因（长错误可展开）+ 可选的重试。
 *
 * ### 为什么不再把整段错误一次性铺开
 * 服务端的 400 原文是一整段 JSON（几百字符、没有空格）。原样铺进聊天流时：
 * 一屏被这一块占满，真正的对话被顶走；而且那段 JSON 对用户**没有可读性**，
 * 他要的是「哪里错了、我该改什么」。所以默认只给 3 行，
 * 超过就收起来，想看原文点「展开」。
 *
 * ### 底色必须够实
 * 用 `errorContainer @ 0.55` 不行：半透明压到页面底上，浅色主题里
 * 混合后是接近白的中粉，与页面背景的分离度只有约 1.3:1 ——
 * 用户看到的是一行「飘着的红字」，认不出这是张错误卡。
 * 所以用实体 `errorContainer` + 一圈错误色描边。
 *
 * ### 为什么带一个「重试」
 * 网络抖动、限流、网关抽风这类失败是**瞬时**的 —— 用户被迫把整段问题重打一遍，
 * 而打错字、换措辞都可能改变结果。一个按钮就能重发上一条消息。
 */
@Composable
internal fun ErrorRow(
    error: String,
    iconPack: IconPack,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    // 长到需要折叠的判据用字符数：错误文案里既有中文也有 JSON，
    // 按行数判断要先测量，反而更绕。80 字符约等于两行中文。
    val collapsible = error.length > COLLAPSIBLE_CHARS
    var expanded by rememberSaveable(error) { mutableStateOf(false) }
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
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = iconPack.stateWarning,
            contentDescription = null,
            tint = scheme.onErrorContainer,
            modifier = Modifier.size(PjmIconSize.Button).padding(top = 1.dp),
        )
        Spacer(Modifier.width(PjmSpacing.Small))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = error,
                style = errorBodyStyle(),
                color = scheme.onErrorContainer,
                maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_LINES,
                overflow = TextOverflow.Ellipsis,
            )
            if (collapsible) {
                TextActionButton(
                    text = stringResource(if (expanded) R.string.chat_error_collapse else R.string.chat_error_expand),
                    onClick = { expanded = !expanded },
                    contentColor = scheme.onErrorContainer,
                )
            }
        }
        if (retryLabel != null && onRetry != null) {
            Spacer(Modifier.width(PjmSpacing.Hair))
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

/** 错误正文样式：14sp / 21sp（乘用户字号倍数），比正文小半档但仍能读中文 */
@Composable
private fun errorBodyStyle() =
    androidx.compose.ui.text.TextStyle(
        fontSize = chatSp(14f),
        lineHeight = chatSp(21f),
    )

/** 折叠时显示的行数 */
private const val COLLAPSED_LINES = 3

/** 超过这个字符数才给「展开」 */
private const val COLLAPSIBLE_CHARS = 80
