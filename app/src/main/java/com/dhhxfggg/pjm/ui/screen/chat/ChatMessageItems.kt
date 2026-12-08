package com.dhhxfggg.pjm.ui.screen.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.MarkdownContent
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.screen.rememberMarkdownBlocks
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel

/**
 * 一条消息的气泡。
 *
 * 三种来源各有各的样子，用户一眼能分清「我说的话」「模型的话」「工具的输出」：
 *  - 用户：右对齐、主色容器、圆角只削右上右下（像「我说出去的」）；
 *  - 模型：左对齐、普通表面容器、**不设宽度上限**；
 *  - 工具：左对齐、描边卡片、**没有气泡形状** —— 它是系统回执，不是对话。
 *
 * 工具输出单独成样式是必要的：它和模型的话混在一起时，
 * 用户会以为模型自己读到了那些数据。
 *
 * ### 为什么模型消息**不设宽度上限**
 * 模型回答经常是代码块、表格、步骤清单 —— 挤在 300dp 里要横向滚动才能看全，
 * 而消息区本来就有整屏的宽度可用。窄屏上限制宽度是为了气泡形状好看，
 * 但代价是**内容读不了**，不值当。
 */
@Composable
internal fun MessageBubble(
    message: ChatMessageEntity,
    iconPack: IconPack,
    /** 这一轮刚要到的用量（消息刚落库、还没被重新读回时的兜底） */
    liveUsage: AiTokenUsage? = null,
    liveRounds: Int = 1,
    /** 最后一条助手消息的 id：只有它能用 liveUsage 兜底 */
    lastAssistantId: Long? = null,
    onRegenerate: (Long) -> Unit = {},
    onCopyCode: (String) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    when (message.role) {
        ChatViewModel.ROLE_USER ->
            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    modifier = Modifier.align(Alignment.TopEnd).widthIn(max = 300.dp),
                    shape =
                        RoundedCornerShape(
                            topStart = 16.dp,
                            topEnd = 4.dp,
                            bottomEnd = 16.dp,
                            bottomStart = 16.dp,
                        ),
                    color = scheme.primaryContainer,
                ) {
                    SelectionContainer {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }

        ChatViewModel.ROLE_TOOL ->
            Column(modifier = Modifier.fillMaxWidth()) {
                // 工具回执默认**折叠成一行**。
                //
                // ### 为什么必须折叠
                // 工具输出是给模型看的原始数据：`list_cabinet` 会把整个清单的
                // JSON 吐出来，`read_app_log` 更是一次几百行。
                // 全部铺在聊天流里时，一屏被一块日志占满、真正的对话被顶到
                // 几千像素之外（实测截图里就是这样，用户只看到一片滚动日志）。
                //
                // 而且这些内容用户**不需要读**：他要的是模型的结论。
                // 所以默认收起，想看原始数据再点开。
                var expanded by remember(message.id) { mutableStateOf(false) }
                val lineCount = remember(message.content) { message.content.count { it == '\n' } + 1 }
                // 收纳行本身也要有**容器**：纯文字悬在消息流里时，
                // 它和模型正文的段落长得一样，用户读不出「这是系统回执」。
                // 用虚线感的淡描边 + 极淡底色，与模型气泡（实心 surface）区分开。
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.inner,
                    color = scheme.surfaceVariant.copy(alpha = 0.22f),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { expanded = !expanded }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (expanded) iconPack.actionChevronDown else iconPack.actionChevron,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.chat_tool_result, message.toolName.orEmpty()),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.chat_tool_lines, lineCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                    }
                }
                if (expanded) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShapes.inner,
                        color = scheme.surface.copy(alpha = 0.82f),
                        border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant),
                    ) {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodySmall,
                            // 等宽字体：工具输出是 JSON / 日志，比例字体看不清结构
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            color = scheme.onSurfaceVariant,
                            // 展开后仍然限高并可滚：一次贴几百行会把列表撑爆
                            modifier =
                                Modifier
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                }
            }

        else ->
            Column(modifier = Modifier.fillMaxWidth()) {
                // 思考过程**独立成卡**、放在答案气泡外面。
                //
                // ### 为什么不能塞进同一个气泡里
                // 上一版把折叠的「思考过程」行放在答案正文的**同一个** Surface 里。
                // 视觉后果很具体：折叠时那一行只有「思考过程」四个字，
                // 紧跟着下面就是答案正文 —— 读起来是「思考过程：」**引出**了
                // 下面那段话，而下面那段其实是**答案**。实测截图里用户
                // 会把英文答案当成思考内容的延续。
                //
                // 拆成两张卡 + 卡间距之后，「上面是附加信息、下面是正文」
                // 的层级靠形状就能立住，不依赖分隔线这种弱信号。
                message.reasoning?.takeIf { it.isNotBlank() }?.let { reasoning ->
                    ReasoningBlock(reasoning = reasoning, iconPack = iconPack)
                    Spacer(Modifier.height(6.dp))
                }
                Surface(
                    modifier = Modifier.align(Alignment.Start),
                    shape =
                        RoundedCornerShape(
                            topStart = 4.dp,
                            topEnd = 16.dp,
                            bottomEnd = 16.dp,
                            bottomStart = 16.dp,
                        ),
                    color = scheme.surface.copy(alpha = 0.9f),
                    border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant),
                ) {
                    Column {
                        // 正文可选中：长按弹出系统的「选择/全选/复制」菜单，
                        // 用户能像在别的应用里一样只复制回答的一段，而不是整条。
                        // 代码块自己有复制按钮，SelectionContainer 与它不冲突。
                        SelectionContainer {
                            MarkdownBody(text = message.content, onCopyCode = onCopyCode)
                        }
                        MessageActions(
                            content = message.content,
                            iconPack = iconPack,
                            // 用量优先取**这条消息自己落库的值** ——
                            // 它是历史消息的唯一真相，切会话、重启后都还在。
                            usage =
                                message.toTokenUsage()
                                    // 兜底：刚落库的那一刻消息还没读回来时，
                                    // 用这一轮的实时值，避免短暂地不显示。
                                    ?: liveUsage?.takeIf { message.id == lastAssistantId },
                            rounds = message.requestRounds.takeIf { it > 0 } ?: liveRounds,
                            onRegenerate = { onRegenerate(message.id) },
                        )
                    }
                }
            }
    }
}

/**
 * 从落库的消息里取 token 用量。
 *
 * 全 0 视为「没有统计」（老消息、或服务端没给 usage），返回 null 让界面不显示 ——
 * 「消耗了 0 个 token」和「不知道消耗了多少」是两件事，不能混。
 */
internal fun ChatMessageEntity.toTokenUsage(): AiTokenUsage? {
    if (promptTokens <= 0 && completionTokens <= 0) return null
    return AiTokenUsage(
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        reasoningTokens = reasoningTokens,
        cachedTokens = cachedTokens,
    )
}

/**
 * 消息下方的动作行。
 *
 * ### 为什么动作行**在气泡里**而不是外面
 * 放在气泡外会和别的消息对齐，看起来像独立的按钮；
 * 放在气泡内、贴着正文下沿，读起来是「这条消息的操作」，
 * 而不是「整屏的操作」。
 *
 * ### 为什么默认**淡**到几乎看不见
 * 复制和重生成是**偶尔**用的操作，平时占位置只会碍眼。
 * 所以整行只留一点透明度的图标，点了才有明确的反馈（提示条）。
 *
 * ### token 用量放在这一行最右边
 * 它和「复制 / 重生成」是同一类东西：都是**这条回答的元信息**，
 * 平时不用看，需要时能找到。放在正文里会打断阅读；
 * 单独一行又太占地方。放在动作行右端、用更小的字号，刚好。
 */
@Composable
internal fun MessageActions(
    content: String,
    iconPack: IconPack,
    usage: AiTokenUsage? = null,
    rounds: Int = 1,
    onRegenerate: (() -> Unit)? = null,
) {
    val copy = rememberCopyAction()
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PjmIconButton(
            icon = iconPack.actionCopy,
            contentDescription = stringResource(R.string.ai_action_copy),
            onClick = { copy(content) },
        )
        if (onRegenerate != null) {
            PjmIconButton(
                icon = iconPack.actionRotate,
                contentDescription = stringResource(R.string.ai_action_regenerate),
                onClick = onRegenerate,
            )
        }
        if (usage != null) {
            Spacer(Modifier.weight(1f))
            UsageBadge(usage = usage, rounds = rounds)
        }
    }
}

/**
 * token 用量标签。
 *
 * ### 为什么显示「输入 + 输出」而不是一个总数
 * 总数看不出问题出在哪。输入巨大说明**历史太长**（该开新会话了），
 * 输出巨大说明模型在长篇大论（可以要求它简短）。两种情况该做的事完全不同。
 *
 * ### 为什么还要显示缓存命中
 * 这是**最省钱**的一项：命中部分通常按 1/10 甚至更低计价。
 * 一次带工具调用的排查，输入动辄上万 token，其中大部分是重复的历史 ——
 * 只看「输入 11736」用户只会觉得贵；标出「其中 9000 命中缓存」才说明
 * 钱花得比看上去少。反过来，命中率为 0 也值得看见（说明这个服务不缓存，
 * 或历史在频繁变化），用户据此可以决定要不要开新会话。
 *
 * 服务端不报缓存字段时（多数网关）就不显示这一项 —— **不估算**。
 *
 * ### 为什么带轮数
 * 一次问答发 9 次请求，用户看到输入 token 是单次的十倍时会以为被坑了。
 * 标出「×9 轮」之后，那些输入是**九段工具结果依次回喂**的结果 ——
 * 这是 agent 的固有成本，不是 bug。不说清楚就成了信任问题。
 */
@Composable
internal fun UsageBadge(
    usage: AiTokenUsage,
    rounds: Int,
) {
    val scheme = MaterialTheme.colorScheme
    // 分三段拼：输入（含缓存明细）、输出、轮数。缺哪段就不拼哪段，
    // 而不是用 0 占位 —— 「没有这项数据」和「这项是 0」必须能区分。
    val parts =
        buildList {
            if (usage.hasCache) {
                add(stringResource(R.string.chat_usage_cached, usage.promptTokens, usage.cachedTokens))
            } else {
                add(stringResource(R.string.chat_usage_prompt, usage.promptTokens))
            }
            add(stringResource(R.string.chat_usage_completion, usage.completionTokens))
            if (rounds > 1) add(stringResource(R.string.chat_usage_rounds, rounds))
        }
    Column(modifier = Modifier.padding(end = 6.dp)) {
        Text(
            text = parts.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant.copy(alpha = 0.55f),
        )
        // 占比：输入 / 输出以本次总消耗为分母，缓存命中率以输入为分母。
        // 不假装知道模型的 context window —— 那需要服务端声明，猜一个只会误导。
        val total = usage.totalTokens.coerceAtLeast(1)
        val inputPct = (usage.promptTokens * 100f / total).toInt()
        val outputPct = (usage.completionTokens * 100f / total).toInt()
        val cachePct = (usage.cacheHitRate * 100f).toInt()
        Text(
            text = stringResource(R.string.chat_usage_share, inputPct, outputPct, cachePct),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant.copy(alpha = 0.55f),
        )
        // 三段比例条：缓存（输入子集，最浅）叠在输入段上，输出段用主色。
        // 宽度按占比分配，肉眼一眼看出「输入多还是输出多」。
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(scheme.outlineVariant.copy(alpha = 0.25f)),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .weight(usage.promptTokens.coerceAtLeast(0).toFloat())
                        .background(scheme.primary.copy(alpha = 0.45f)),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .weight(usage.completionTokens.coerceAtLeast(0).toFloat())
                        .background(scheme.primary),
            )
        }
    }
}

/**
 * 正在流式生成的模型消息。
 *
 * 与已完成的模型消息**同一个渲染路径**（[MarkdownBody]）——
 * 否则会出现「生成完的那一刻版式突变」，用户会以为出了什么错。
 */
@Composable
internal fun StreamingBubble(
    text: String,
    onCopyCode: (String) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier.align(Alignment.TopStart),
            shape =
                RoundedCornerShape(
                    topStart = 4.dp,
                    topEnd = 16.dp,
                    bottomEnd = 16.dp,
                    bottomStart = 16.dp,
                ),
            color = scheme.surface.copy(alpha = 0.9f),
            border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant),
        ) {
            MarkdownBody(text = text, onCopyCode = onCopyCode)
        }
    }
}

/**
 * 推理过程：默认**折叠**。
 *
 * ### 为什么默认折叠
 * 推理过程往往比正文还长，而且大多数用户不关心。
 * 摊开会让回答变成两倍长度，用户要自己找哪段是答案。
 * 折叠起来只留一行「思考过程」，想看的人点开。
 *
 * ### 为什么它是**独立的一张卡**
 * 它不放在答案气泡里（见 [MessageBubble] 的注释）：折叠时只有一行字，
 * 挤在答案气泡顶部会被读成「思考过程：」引出了下面的正文。
 * 独立成卡后，它自己是一个完整的小方块，语义上不再和正文粘连。
 */
@Composable
internal fun ReasoningBlock(
    reasoning: String,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .background(scheme.surfaceVariant.copy(alpha = 0.28f)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.ai_reasoning_title),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) iconPack.actionChevron else iconPack.actionChevronDown,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
        if (expanded) {
            PjmDivider(modifier = Modifier.padding(horizontal = 10.dp))
            Text(
                text = reasoning,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 9.dp),
            )
        }
    }
}

/**
 * Markdown 正文。
 *
 * 解析**放在后台线程**：CommonMark 的 parse 对 16KB 文档约 0.37ms，
 * 66KB 约 1.6ms（实测）。流式输出时每批 token 都要重解析，
 * 放主线程会掉帧。
 */
@Composable
internal fun MarkdownBody(
    text: String,
    onCopyCode: (String) -> Unit = {},
) {
    val blocks by rememberMarkdownBlocks(text)
    MarkdownContent(
        blocks = blocks,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        onCopyCode = onCopyCode,
    )
}

/** 把文本复制到剪贴板并提示 */
@Composable
internal fun rememberCopyAction(): (String) -> Unit {
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.ai_copied)
    return remember(copiedMsg) {
        { content: String ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("pjm_ai", content))
            AppNoticeBus.info(title = copiedMsg)
        }
    }
}
