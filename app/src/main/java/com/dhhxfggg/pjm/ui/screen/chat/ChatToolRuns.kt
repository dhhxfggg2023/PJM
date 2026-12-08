package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel

/**
 * 聊天列表里的一行。
 *
 * 消息本身是一种；连续的同名工具回执合成 [ToolGroup] 是另一种 ——
 * 否则一次排查能连出十行「工具 read_app_log 的结果」，整屏都是壳。
 */
internal sealed interface ChatDisplayItem {
    /** LazyColumn 的稳定 key */
    val key: String

    /** LazyColumn 的 contentType（结构不同的项不能复用） */
    val contentType: String

    /** 单独一条消息 */
    data class Single(
        val message: ChatMessageEntity,
    ) : ChatDisplayItem {
        override val key: String = "m-${message.id}"
        override val contentType: String = message.role
    }

    /** 连续的同名工具回执 */
    data class ToolGroup(
        val toolName: String,
        val messages: List<ChatMessageEntity>,
    ) : ChatDisplayItem {
        override val key: String = "tg-${messages.first().id}"
        override val contentType: String = "tool-group"
    }
}

/**
 * 把消息列表里**连续且同名**的工具回执合成一组。
 *
 * 只合成紧挨着的同一种工具：中间夹了别的东西就断开 ——
 * 否则「先查清单、再看日志、又查清单」会被合成一组，
 * 时间的先后顺序就丢了。
 */
internal fun groupToolRuns(messages: List<ChatMessageEntity>): List<ChatDisplayItem> {
    val out = mutableListOf<ChatDisplayItem>()
    var run = mutableListOf<ChatMessageEntity>()
    var runName: String? = null

    fun flushRun() {
        if (run.isEmpty()) return
        val name = runName
        if (name != null && run.size > 1) {
            out.add(ChatDisplayItem.ToolGroup(toolName = name, messages = run.toList()))
        } else {
            run.forEach { out.add(ChatDisplayItem.Single(it)) }
        }
        run = mutableListOf()
        runName = null
    }

    messages.forEach { message ->
        val isTool = message.role == ChatViewModel.ROLE_TOOL
        if (isTool) {
            val name = message.toolName.orEmpty()
            if (runName != null && runName != name) flushRun()
            runName = name
            run.add(message)
        } else {
            flushRun()
            out.add(ChatDisplayItem.Single(message))
        }
    }
    flushRun()
    return out
}

/**
 * 一组连续的同名工具回执。
 *
 * 折叠时只占一行「工具 read_app_log ×10」；展开后按顺序列出每一段的原始输出。
 * 每段仍各自限高可滚 —— 一次贴几百行会把列表撑爆。
 */
@Composable
internal fun ToolResultGroup(
    messages: List<ChatMessageEntity>,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    // 用 rememberSaveable 而不是 remember：这张卡在 LazyColumn 里，
    // 滚出屏幕后会被回收、组合被销毁 —— 普通 remember 会跟着丢掉状态，
    // 用户滚回来时卡片已经自己折上了（表现为「无缘无故自己关闭」）。
    // LazyColumn 按 item key 提供了 saveable 容器，所以这里的展开状态
    // 能跨回收存活，并且只在真的换了这一组（key 变）时才重置。
    var expanded by rememberSaveable(messages.first().id) { mutableStateOf(false) }
    val toolName = messages.first().toolName.orEmpty()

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
                    text = stringResource(R.string.chat_tool_group, toolName, messages.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (expanded) {
            messages.forEachIndexed { index, message ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.chat_tool_group_item, index + 1, messages.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.inner,
                    color = scheme.surface.copy(alpha = 0.82f),
                    border = BorderStroke(0.5.dp, scheme.outlineVariant),
                ) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        color = scheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}
