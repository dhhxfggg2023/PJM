package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel

/** 输入框上方的快捷 Prompt 建议胶囊列表 */
private val QUICK_PROMPTS =
    listOf(
        "📊 总结资源柜文件分布",
        "🔍 查找相似与重复图片",
        "📝 查看并分析系统日志",
        "⚡ 检查存储分布与热力图",
    )

/**
 * 首屏示例问题。
 *
 * ### 为什么不是「居中一个大图标 + 几句话」
 * 聊天页首屏的空白本来是最显眼的位置。把图标和标题居中摆在正中、
 * 示例均匀铺开，看起来像一张「还没有内容」的占位页 —— 用户读完标题就卡住，
 * 不知道该干什么，也不会意识到那几条是**可以点的**。
 *
 * 所以：顶部一段引导（图标 + 标题 + 一句说明「点一条填进输入框」），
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
    /** 生成中插话：用户输入了新内容时点它，取消当前生成并立即发送。null = 不支持插话 */
    onSendInterrupt: ((String) -> Unit)? = null,
    /** 选一张图随消息发出去；null = 当前模型不支持看图，不显示按钮 */
    onPickImage: (() -> Unit)? = null,
    /** 已选好、正等着随下一条消息发出去的图（缩略图 URL / 本地 URI） */
    pendingImageUri: String? = null,
    /** 撤掉待发送的图 */
    onClearImage: () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    // 生成中也要能输入插话：busy 时输入框仍可编辑。
    val inputEnabled = enabled || busy
    // 有图也算能发：「只发一张图，不带字」是完全正常的用法 ——
    // 用户拍张照问「这是什么」时，输入框就是空的。
    val canSend = inputEnabled && (text.isNotBlank() || pendingImageUri != null)
    val interruptHandler = if (busy && text.isNotBlank()) onSendInterrupt else null
    val canInterrupt = interruptHandler != null
    // 在组合期取好：drawBehind 的 lambda 不在组合作用域里，读不到 MaterialTheme。
    val dividerColor = MaterialTheme.colorScheme.outlineVariant

    Column(modifier = Modifier.fillMaxWidth()) {
        // 待发送的图片预览：贴在输入框上方，带一个撤掉按钮。
        // 不做成「发出去之后才知道发了什么」—— 图片是最容易选错的东西。
        if (pendingImageUri != null) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = PjmSpacing.ScreenGutter, end = PjmSpacing.ScreenGutter, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = pendingImageUri,
                    contentDescription = stringResource(R.string.chat_image_pending),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.chat_image_attached),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                PjmIconButton(
                    icon = iconPack.actionClose,
                    contentDescription = stringResource(R.string.chat_image_remove),
                    onClick = onClearImage,
                )
            }
        }

        // 当输入框为空且未在生成中时，显示快捷 Prompt 建议胶囊
        if (text.isBlank() && !busy && pendingImageUri == null) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = PjmSpacing.ScreenGutter, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                QUICK_PROMPTS.forEach { prompt ->
                    PjmChip(
                        selected = false,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onTextChange(prompt.substringAfter(" ").trim())
                        },
                        label = prompt,
                    )
                }
            }
        }

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    // 不加 imePadding：窗口用 adjustPan，键盘弹起时整个窗口上移，
                    // 输入行自然贴着键盘，不会在它和键盘之间留出一大片空白。
                    .padding(horizontal = PjmSpacing.ScreenGutter, vertical = 8.dp)
                    // 上边一条细分隔线，把「输入区」和「内容区」分开。
                    .drawBehind {
                        val strokeWidth = 1.dp.toPx()
                        drawLine(
                            color = dividerColor,
                            start = Offset(0f, strokeWidth / 2f),
                            end = Offset(size.width, strokeWidth / 2f),
                            strokeWidth = strokeWidth,
                        )
                    },
            verticalAlignment = Alignment.Bottom,
        ) {
            // 发图入口：模型不看图时**不显示**，而不是显示一个点了必然失败的按钮。
            if (onPickImage != null) {
                PjmIconButton(
                    icon = iconPack.actionImage,
                    contentDescription = stringResource(R.string.chat_pick_image),
                    enabled = inputEnabled,
                    onClick = onPickImage,
                )
                Spacer(Modifier.width(4.dp))
            }
            PjmTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier.weight(1f),
                placeholder = stringResource(R.string.chat_input_hint),
                enabled = inputEnabled,
                singleLine = false,
                maxLines = 4,
            )
            Spacer(Modifier.width(8.dp))
            // 按钮自己带一个小圆底：整行底色已去掉，图标压在壁纸上可能看不清，
            // 给按钮单独一个与输入框同色的小圆底，既保对比又不出现大色块。
            if (busy && canInterrupt) {
                // 生成中用户输入了插话：在停止按钮左边给一个「立即发送」，
                // 点了取消当前生成、马上回答这条新的。
                PjmIconButton(
                    icon = iconPack.actionSend,
                    contentDescription = stringResource(R.string.chat_send_interrupt),
                    onClick = {
                        val payload = text.trim()
                        if (payload.isNotEmpty()) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onTextChange("")
                            interruptHandler.invoke(payload)
                        }
                    },
                )
                Spacer(Modifier.width(4.dp))
            }
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp) {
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
                            // 只发一张图、不带字也是合法请求：判定条件是
                            // 「有字或有图」，不是「有字」。
                            if (payload.isNotEmpty() || pendingImageUri != null) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onTextChange("")
                                onSend(payload)
                            }
                        },
                    )
                }
            }
        }
    }
}

/**
 * 输入框**下方**的常驻统计行：上下文占用 + 累计 token。
 *
 * ### 为什么从消息卡片挪到这里
 * 这两个数字描述的都是**整个会话**，不是某一条回答：一屏里每条回答各挂一组，
 * 用户反而看不出「这次对话一共花了多少」。放在输入框下面之后：
 *  - 只有一份，任何时候都能读到，不用滚动去找最新那条；
 *  - 与输入框同一条视觉带，属于「当前对话的状态栏」，不属于某条消息。
 *
 * ### 为什么上下文占用要写「/ 窗口」
 * 只写「已占用 12.3k」用户不知道离上限还有多远 —— 而「该不该开新会话」
 * 恰恰取决于这个距离。分母来自服务端 `/models` 声明的 `context_window`；
 * 服务端没声明时**只显示绝对值**，不猜一个分母（猜错比不显示更糟）。
 *
 * ### 数据来源
 * 上限取当前模型的 `contextWindow`；已占用取最近一次回答的输入 token
 * （`promptTokens` 就是这一轮实际喂进去的全部历史 + 本轮提问，是唯一准确的占用值）。
 * 累计值取当前会话所有消息的用量之和。
 */
@Composable
internal fun ChatUsageFooter(
    /** 当前模型的上下文窗口；null = 服务端没声明，不显示百分比 */
    contextWindow: Int?,
    /** 最近一次回答的用量；null = 还没问过或服务端没给 */
    lastUsage: AiTokenUsage?,
    /** 最近一次回答发了几次请求 */
    lastRounds: Int,
    /** 本会话累计用量 */
    totalUsage: AiTokenUsage,
) {
    val scheme = MaterialTheme.colorScheme
    // 什么都没有时不占位：首屏空对话不需要一行「累计 0」。
    if (lastUsage == null && !totalUsage.hasData) return

    // 一行居中、用「·」分段。
    //
    // 不用「左边一段 + Spacer + 右边一段」的两栏：这两段都很长
    // （「上下文 2.7k / 1.0M（0%）」+「累计输入 2.7k · 输出 87 · 缓存命中 0」），
    // 两栏一起挤在一行里时 Compose 会把带 weight 的那一侧压到零宽 ——
    // 左边整段直接消失。拼成一句话、只留一个 Text，宽度由布局统一决定，
    // 超宽时整体省略，至少不会「半句不见了」。
    val parts =
        buildList {
            val used = lastUsage?.promptTokens ?: 0
            if (contextWindow != null && contextWindow > 0) {
                add(
                    stringResource(
                        R.string.chat_footer_context,
                        formatTokens(used),
                        formatTokens(contextWindow),
                        // 占用率可能超过 100%（服务端给的窗口未必准），封顶显示 100。
                        (used * 100L / contextWindow).coerceAtMost(100L).toInt(),
                    ),
                )
            } else if (used > 0) {
                add(stringResource(R.string.chat_footer_context_nolimit, formatTokens(used)))
            }
            if (lastRounds > 1) add(stringResource(R.string.chat_footer_rounds, lastRounds))
            // 缓存命中单独标出来 —— 它是最省钱的一项，
            // 命中率高说明历史被复用，用户据此知道钱没白花。
            if (totalUsage.hasCache) {
                add(
                    stringResource(
                        R.string.chat_footer_cached_in,
                        formatTokens(totalUsage.promptTokens),
                        formatTokens(totalUsage.cachedTokens),
                        formatTokens(totalUsage.completionTokens),
                    ),
                )
            } else if (totalUsage.hasData) {
                add(
                    stringResource(
                        R.string.chat_footer_hint,
                        formatTokens(totalUsage.promptTokens),
                        formatTokens(totalUsage.completionTokens),
                        formatTokens(totalUsage.cachedTokens),
                    ),
                )
            }
        }

    if (parts.isEmpty()) return

    Text(
        text = parts.joinToString(" · "),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PjmSpacing.ScreenGutter, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall,
        color = scheme.onSurfaceVariant.copy(alpha = 0.5f),
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * token 数的紧凑写法：`950`、`12.3k`、`1.0M`。
 *
 * 统计行的宽度有限，`1234567` 这种七位数会把上下文占用挤到别的行。
 * 一位小数足够 —— 用户看的是量级（「一万多」还是「一百万」），
 * 不是精确到个位的计数。
 */
internal fun formatTokens(value: Int): String =
    when {
        value < 1000 -> value.toString()
        value < 1_000_000 -> String.format("%.1fk", value / 1000f)
        else -> String.format("%.1fM", value / 1_000_000f)
    }
