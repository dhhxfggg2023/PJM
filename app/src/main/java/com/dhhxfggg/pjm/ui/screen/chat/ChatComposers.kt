package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.ui.component.PjmChatComposer
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import java.util.Locale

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
    /** 打开附件面板（相册 / 文件 / 资源柜）。附件本身由外层持有 */
    onPickAttachment: (() -> Unit)? = null,
    /** 附件面板是否展开（按钮点亮用） */
    attachmentPanelOpen: Boolean = false,
) {
    val haptics = LocalHapticFeedback.current
    // 生成中也要能输入插话：busy 时输入框仍可编辑。
    val inputEnabled = enabled || busy
    // 能不能发：**输入框里有没有字不看这里** —— 附件由外层的待发送列表持有。
    // 这一层只负责「按钮是否可点」，判定条件交给外层（见 ChatScreen.doSend）。
    val canSend = inputEnabled || busy
    val interruptHandler = if (busy && text.isNotBlank()) onSendInterrupt else null

    Column(modifier = Modifier.fillMaxWidth()) {
        // 当输入框为空且未在生成中时，显示快捷 Prompt 建议胶囊
        // —— 已按用户要求删除：不要「教用户怎么问」的东西。

        PjmChatComposer(
            value = text,
            onValueChange = onTextChange,
            iconPack = iconPack,
            placeholder = stringResource(R.string.chat_input_hint),
            modifier =
                Modifier
                    .fillMaxWidth()
                    // 键盘弹起时窗口用 imePadding 让位（见 ChatScreen 顶部注释），
                    // 这里只负责「输入卡与两侧、与底边之间」的留白：
                    // 左右 12dp 与官方客户端的输入卡一致，比正文卡片的 16dp 略窄 ——
                    // 输入区贴着屏幕边缘时会显得比内容还宽，视觉上「浮在外面」。
                    .padding(horizontal = PjmSpacing.Normal)
                    .padding(top = PjmSpacing.Hair, bottom = PjmSpacing.CardGap),
            enabled = inputEnabled,
            busy = busy,
            canSend = canSend,
            onSend = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                // **不在这里清空输入框**：附件可能一张都读不出来，那时消息根本没发出去，
                // 先清空会让用户打了半天的字凭空消失（而且失败时没有任何提示）。
                // 草稿归调用方（ChatScreen.doSend）管：确认要发的那一刻才清。
                onSend(text.trim())
            },
            onStop = onStop,
            onPickAttachment = onPickAttachment,
            attachmentSlotActive = attachmentPanelOpen,
            onSendInterrupt =
                interruptHandler?.let { handler ->
                    {
                        val payload = text.trim()
                        if (payload.isNotEmpty()) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            // 同上：清空由调用方在真正发送时做
                            handler.invoke(payload)
                        }
                    }
                },
        )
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
            // 缓存命中率直接展示在一次请求的输入里占了多少 ——
            // "命中 750 token" 脱离分母看不出省了多少，百分比才是一眼可读的指标。
            if (lastUsage != null && lastUsage.cacheHitRate > 0f) {
                add(stringResource(R.string.chat_footer_cache_hit, "${(lastUsage.cacheHitRate * 100).toInt()}%"))
            }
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
        // 别再压透明度：`onSurfaceVariant` 本身就是「可读但弱于正文」的那一档
        // （见 `PjmButtons.TextActionButton` 的说明），再乘 0.5 就掉到看不清了 ——
        // 真机反馈「最下面的消耗字太淡」正是这里。次要信息靠字号区分，不靠把字调没。
        color = scheme.onSurfaceVariant,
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
        value < 1_000_000 -> String.format(Locale.ROOT, "%.1fk", value / 1000f)
        else -> String.format(Locale.ROOT, "%.1fM", value / 1_000_000f)
    }
