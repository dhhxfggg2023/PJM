package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 会话列表弹窗。
 *
 * 聊天记录明文存在本机，所以「删一个会话」与「清空全部」都属于不可逆操作 ——
 * 「清空全部」必须二次确认，删单个会话只删自己刚点的那个，风险面小。
 */
@Composable
internal fun ChatSessionDialog(
    sessions: List<ChatSessionEntity>,
    currentSessionId: String?,
    iconPack: IconPack,
    onOpen: (String) -> Unit,
    onPin: (String, Boolean) -> Unit,
    onGroup: (String, String?) -> Unit,
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showClearConfirm by remember { mutableStateOf(false) }
    // 待删除的那条会话：点删除图标先落到这里，弹二次确认。
    // 点一下就真删太危险 —— 会话是用户的聊天记录，删掉无法恢复，
    // 而删除图标就在每一行右侧，误触一次就永久丢失。
    var pendingDelete by remember { mutableStateOf<ChatSessionEntity?>(null) }
    var query by remember { mutableStateOf("") }
    var pendingGroup by remember { mutableStateOf<ChatSessionEntity?>(null) }
    var groupInput by remember { mutableStateOf("") }
    val visible =
        sessions.filter { session ->
            query.isBlank() || session.title.contains(query, ignoreCase = true)
        }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_action_sessions),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
        dismissButton = {
            if (sessions.isNotEmpty()) {
                DangerActionButton(
                    text = stringResource(R.string.ai_action_clear_history),
                    onClick = { showClearConfirm = true },
                )
            }
        },
    ) {
        if (sessions.isNotEmpty()) {
            PjmTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.chat_session_search_hint),
                singleLine = true,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
        }
        if (visible.isEmpty()) {
            Text(
                text = stringResource(R.string.ai_no_session),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
            ) {
                items(visible, key = { it.id }, contentType = { "session" }) { session ->
                    SessionRow(
                        title = session.title,
                        updatedAt = session.updatedAt,
                        pinned = session.pinned,
                        groupName = session.groupName,
                        active = session.id == currentSessionId,
                        iconPack = iconPack,
                        onClick = {
                            onOpen(session.id)
                            onDismiss()
                        },
                        onPin = { onPin(session.id, !session.pinned) },
                        onGroup = {
                            pendingGroup = session
                            groupInput = session.groupName.orEmpty()
                        },
                        onDelete = { pendingDelete = session },
                    )
                }
            }
        }
    }

    pendingGroup?.let { target ->
        PjmAeroDialog(
            onDismissRequest = { pendingGroup = null },
            title = stringResource(R.string.chat_session_group),
            confirmButton = {
                TextActionButton(
                    text = stringResource(R.string.chat_session_group_ok),
                    onClick = {
                        onGroup(target.id, groupInput.trim().ifBlank { null })
                        pendingGroup = null
                    },
                )
            },
            dismissButton = {
                TextActionButton(text = stringResource(R.string.ai_cancel), onClick = { pendingGroup = null })
            },
        ) {
            PjmTextField(
                value = groupInput,
                onValueChange = { groupInput = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.chat_session_group_hint),
                singleLine = true,
            )
        }
    }

    // 删单条会话：二次确认（不可恢复）
    pendingDelete?.let { target ->
        PjmAeroDialog(
            onDismissRequest = { pendingDelete = null },
            title = stringResource(R.string.chat_delete_confirm_title),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.chat_delete_confirm_action),
                    onClick = {
                        pendingDelete = null
                        onDelete(target.id)
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { pendingDelete = null },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.chat_delete_confirm_desc, target.title),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }

    // 清空全部：二次确认
    if (showClearConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showClearConfirm = false },
            title = stringResource(R.string.ai_clear_history_confirm_title),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.ai_clear_history_confirm),
                    onClick = {
                        showClearConfirm = false
                        onClearAll()
                        onDismiss()
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showClearConfirm = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.ai_clear_history_confirm_desc, sessions.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * 会话列表里的一行：标题 + 时间 + 删除。
 *
 * ### 为什么必须带时间
 * 会话标题取的是第一句话，而用户经常用同一句话开好几个会话
 *（几条会话可能同名，都叫「资源柜里现在有哪些文件？」）——
 * 只显示标题的话，列表上是三行**一模一样**的字，根本不知道自己点哪个。
 * 带上「什么时候聊的」立刻能分辨。
 *
 * ### 为什么删除按钮是灰的、且不占满高
 * 用 `danger = true` 的实心红图标时，一行一个，三个红垃圾桶排在列表右侧 ——
 * **比会话标题本身更吸引视线**，看起来像一个删除面板。
 * 删除是低频动作，不该抢标题的位置；留灰、只在按下时有反馈即可。
 */
@Composable
internal fun SessionRow(
    title: String,
    updatedAt: Long,
    pinned: Boolean,
    groupName: String?,
    active: Boolean,
    iconPack: IconPack,
    onClick: () -> Unit,
    onPin: () -> Unit,
    onGroup: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .background(if (active) scheme.primaryContainer.copy(alpha = 0.45f) else scheme.surface.copy(alpha = 0.7f))
                .clickable(onClick = onClick)
                .padding(start = PjmSpacing.Roomy, end = PjmSpacing.Hair, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) scheme.onPrimaryContainer else scheme.onSurface,
                maxLines = 1,
            )
            Text(
                text =
                    listOfNotNull(
                        if (pinned) stringResource(R.string.chat_session_pin) else null,
                        groupName,
                        formatSessionTime(updatedAt, todayLabel = stringResource(R.string.chat_time_today), yesterdayLabel = stringResource(R.string.chat_time_yesterday)),
                    ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
        PjmIconButton(
            icon = iconPack.actionBookmark,
            contentDescription = stringResource(if (pinned) R.string.chat_session_unpin else R.string.chat_session_pin),
            onClick = onPin,
        )
        PjmIconButton(
            icon = iconPack.actionTag,
            contentDescription = stringResource(R.string.chat_session_group),
            onClick = onGroup,
        )
        PjmIconButton(
            icon = iconPack.actionDelete,
            contentDescription = stringResource(R.string.action_delete),
            onClick = onDelete,
        )
    }
}
