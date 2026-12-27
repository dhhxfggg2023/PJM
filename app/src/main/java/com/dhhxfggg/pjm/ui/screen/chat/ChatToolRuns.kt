package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.ToolStreamEvent
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel

/**
 * 聊天列表里的一行。
 *
 * 一轮 = 一条 user 提问 + 其后所有工具回执 + 最终 assistant 回答。
 * 一轮里若用了工具或产生了思考过程，这些内容收成 [RoundProcess] 一行摘要，
 * 放在回答气泡上方；点开才看每一步。回答正文本身始终正常显示。
 */
@Immutable
internal sealed interface ChatDisplayItem {
    /** LazyColumn 的稳定 key */
    val key: String

    /** LazyColumn 的 contentType（结构不同的项不能复用） */
    val contentType: String

    /** 单独一条消息（user 或 assistant） */
    data class Single(
        val message: ChatMessageEntity,
        /** 这条 assistant 的思考过程已被收进 RoundProcess，气泡里不再重复显示 */
        val hideReasoning: Boolean = false,
    ) : ChatDisplayItem {
        override val key: String = "m-${message.id}"
        override val contentType: String = message.role
    }

    /** 一轮里的过程：工具回执 + 思考过程，折叠成一行 */
    data class RoundProcess(
        // groupToolRuns 每次用 `tools.toList()` 生成全新只读列表，之后不再原地修改
        val tools: List<ChatMessageEntity>,
        val reasoning: String?,
        /** 用于稳定 key 与 rememberSaveable：这一轮回答的 id（可能暂无回答） */
        val anchorId: Long,
    ) : ChatDisplayItem {
        override val key: String = "rp-$anchorId"
        override val contentType: String = "round-process"

        val stepCount: Int get() = tools.size + if (reasoning.isNullOrBlank()) 0 else 1
    }
}

/**
 * 按「轮」分组消息。
 *
 * 一轮从一条 user 消息开始，到下一个 user 之前结束。轮内的工具回执与
 * assistant 的思考过程合成一条 [RoundProcess]，回答正文仍是 [Single]。
 * 信息一条不丢，但多步排查时不再有十几行折叠壳占满屏幕。
 */
internal fun groupToolRuns(messages: List<ChatMessageEntity>): List<ChatDisplayItem> {
    val out = mutableListOf<ChatDisplayItem>()
    var tools = mutableListOf<ChatMessageEntity>()
    var reasoning: String? = null
    var assistant: ChatMessageEntity? = null
    var anchor = 0L

    fun flushRound() {
        val answer = assistant
        val hasProcess = tools.isNotEmpty() || !reasoning.isNullOrBlank()
        if (hasProcess) {
            out.add(ChatDisplayItem.RoundProcess(tools.toList(), reasoning, anchor))
        }
        if (answer != null) {
            out.add(ChatDisplayItem.Single(answer, hideReasoning = hasProcess))
        }
        tools = mutableListOf()
        reasoning = null
        assistant = null
        anchor = 0L
    }

    messages.forEach { message ->
        when (message.role) {
            ChatViewModel.ROLE_USER -> {
                flushRound()
                out.add(ChatDisplayItem.Single(message))
            }
            ChatViewModel.ROLE_TOOL -> {
                if (anchor == 0L) anchor = message.id
                tools.add(message)
            }
            else -> { // assistant
                if (anchor == 0L) anchor = message.id
                assistant = message
                if (!message.reasoning.isNullOrBlank()) reasoning = message.reasoning
            }
        }
    }
    flushRound()
    return out
}

/**
 * 一轮过程的折叠行：默认只占一行「本轮执行了 N 步」。
 *
 * 展开后按时间顺序列出思考过程与每一次工具回执，每段各自限高可滚 ——
 * 一次贴几百行日志仍不会把列表撑爆。
 */
@Composable
internal fun RoundProcessBlock(
    item: ChatDisplayItem.RoundProcess,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    // 用 rememberSaveable：LazyColumn 回收后展开状态要保留，换轮（key 变）才重置。
    var expanded by rememberSaveable(item.key) { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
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
                        .padding(horizontal = PjmSpacing.Compact, vertical = PjmSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (expanded) iconPack.actionChevronDown else iconPack.actionChevron,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(PjmSpacing.Tight))
                Text(
                    text = stringResource(R.string.chat_round_process, item.stepCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (expanded) {
            Spacer(Modifier.height(PjmSpacing.Hair))
            Column(modifier = Modifier.fillMaxWidth().padding(start = PjmSpacing.Small)) {
                item.reasoning?.takeIf { it.isNotBlank() }?.let { text ->
                    ProcessStep(
                        label = stringResource(R.string.chat_round_step_reasoning),
                        text = text,
                    )
                }
                item.tools.forEach { tool ->
                    ProcessStep(
                        label = toolStepLabel(tool),
                        text = tool.content,
                    )
                }
            }
        }
    }
}

/**
 * 一条工具回执的标题。
 *
 * 按**结局**给不同的说法，而不是一律「工具 X」：
 * - 被授权策略拒绝 → 明说「被授权策略拒绝」，这是用户判断闸门有没有在起作用的唯一信号；
 * - 执行出错 → 明说「执行失败」；
 * - 成功 → 工具名 + 「已执行」。
 *
 * 三者在正文里长得一样（都是一段带边界标记的文本），
 * 所以结局必须单独从 [ChatMessageEntity.toolStatus] 取，不能从 content 里猜。
 */
@Composable
private fun toolStepLabel(tool: ChatMessageEntity): String {
    val name = tool.toolName.orEmpty()
    return when (tool.toolStatus) {
        "denied" -> stringResource(R.string.chat_tool_step_denied, name)
        "error" -> stringResource(R.string.chat_tool_step_error, name)
        "ok" -> stringResource(R.string.chat_tool_step_ok, name)
        else -> stringResource(R.string.chat_round_step_tool, name)
    }
}

@Composable
private fun ProcessStep(
    label: String,
    text: String,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (text.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = AppShapes.inner,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.15f),
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(PjmSpacing.Small),
                )
            }
        }
    }
}

/**
 * 本轮进行中的实时过程：思考增量 + 工具逐条状态，不等整轮结束即可查看。
 * 默认展开，让用户直接看到「正在做什么」；点标题可折叠。
 */
@Composable
internal fun LiveProcessBlock(
    reasoning: String,
    events: List<ToolStreamEvent>,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    val started = events.count { it is ToolStreamEvent.Started }
    val running = started - events.count { it is ToolStreamEvent.Finished }
    var expanded by remember { mutableStateOf(true) }
    Column(modifier = Modifier.fillMaxWidth()) {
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
                        .padding(horizontal = PjmSpacing.Compact, vertical = PjmSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (expanded) iconPack.actionChevronDown else iconPack.actionChevron,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(PjmSpacing.Tight))
                Text(
                    text = stringResource(R.string.chat_live_process, started, running.coerceAtLeast(0)),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (expanded) {
            Spacer(Modifier.height(PjmSpacing.Hair))
            Column(modifier = Modifier.fillMaxWidth().padding(start = PjmSpacing.Small)) {
                if (reasoning.isNotBlank()) {
                    ProcessStep(
                        label = stringResource(R.string.chat_round_step_reasoning),
                        text = reasoning,
                    )
                }
                events.forEach { event ->
                    val label =
                        when (event) {
                            is ToolStreamEvent.Started ->
                                stringResource(R.string.chat_tool_step_running, event.toolName)
                            is ToolStreamEvent.Finished ->
                                when (event.status) {
                                    "denied" -> stringResource(R.string.chat_tool_step_denied, event.toolName)
                                    "error" -> stringResource(R.string.chat_tool_step_error, event.toolName)
                                    else -> stringResource(R.string.chat_tool_step_ok, event.toolName)
                                }
                        }
                    ProcessStep(label = label, text = "")
                }
            }
        }
    }
}
