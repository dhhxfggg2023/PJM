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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

/**
 * 顶栏上的人格标签。
 *
 * @param onClick 点击切换人格；**null = 库里只有一份人格**，没什么可切的 ——
 *   这时它只是一个状态标签。只有一份时弹窗里也只有那一行（点它还是它自己），
 *   弹出来等于没得选。
 */
@Composable
internal fun PersonaChip(
    label: String,
    iconPack: IconPack,
    onClick: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = AppShapes.pill,
        color = scheme.surfaceVariant.copy(alpha = 0.45f),
        // clip 必须在 clickable 之前：Surface 自己的圆角只裁背景，
        // 涟漪用的是 clickable 那一层的方形边界（同样的毛病在发送按钮上出现过）
        modifier =
            if (onClick == null) {
                Modifier
            } else {
                Modifier.clip(AppShapes.pill).clickable(onClick = onClick)
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = iconPack.persona,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.size(12.dp),
            )
            Spacer(Modifier.width(PjmSpacing.Hair))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 切换这个对话的人格。
 *
 * ### 弹窗里只有人格本身：行数 == 人格份数
 * 早先这里额外插一行「跟随默认」，而默认那份人格在下面又会列一次：
 * 库里有 2 份人格，弹窗却给出 3 个选项，用户按份数一数就认为「凭空多了一份」。
 * 现在行只由 [personaOptions] 从 [AiPersonaBook.personas] 生成，有几份就是几行。
 *
 * ### 「跟随默认」去哪了
 * 默认那份人格的那一行**就是**「跟随默认」：点它写回 `null`（不指定），
 * 以后改默认人格时这个对话跟着变；点其它任意一份则固定不变。
 * 默认那份带「默认」标记，当前生效的那一行打勾。
 *
 * ### 只有一份人格时不显示弹窗
 * 那一行既是「默认」也是「跟随默认」，弹出来只有一个已选中、点了没反应的选项。
 * （入口本身会被上层隐藏，这里再兜一道。）
 */
@Composable
internal fun PersonaPickerDialog(
    book: AiPersonaBook,
    sessionPersonaId: String?,
    iconPack: IconPack,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    if (book.personas.size <= 1) return

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_persona_dialog_title),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.chat_persona_dialog_desc),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(personaOptions(book, sessionPersonaId), key = { it.persona.id }) { option ->
                    val subtitle =
                        option.persona.prompt
                            .trim()
                            .ifBlank { null }
                    PersonaOptionRow(
                        icon = iconPack.persona,
                        title =
                            option.persona.name.ifBlank {
                                stringResource(R.string.ai_personas_untitled)
                            },
                        subtitle = subtitle,
                        trailing =
                            if (option.persona.id == book.defaultId) {
                                stringResource(R.string.ai_personas_default)
                            } else {
                                null
                            },
                        selected = option.selected,
                        onClick = { onPick(option.pick) },
                    )
                }
            }
        }
    }
}

/**
 * 人格弹窗里的一行。
 *
 * @property selected 这一行是不是当前生效的人格（跟随默认时就是默认那份）
 * @property pick 点这一行要写回会话的人格 id；`null` = 跟随默认
 */
internal data class PersonaOption(
    val persona: AiPersona,
    val selected: Boolean,
    val pick: String?,
)

/**
 * 由人格列表生成弹窗的行 —— **不补行、不复用**：N 份人格就是 N 行。
 *
 * 默认那份人格承担「跟随默认」：点它写回 `null`，将来默认人格换了，
 * 这个对话跟着换；点别的那份则固定不变。
 */
internal fun personaOptions(
    book: AiPersonaBook,
    sessionPersonaId: String?,
): List<PersonaOption> {
    val effectiveId = book.resolve(sessionPersonaId).id
    return book.personas.map { persona ->
        PersonaOption(
            persona = persona,
            selected = persona.id == effectiveId,
            pick = persona.id.takeIf { it != book.defaultId },
        )
    }
}

/** 人格弹窗里的一行 */
@Composable
internal fun PersonaOptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
    trailing: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .clickable(onClick = onClick)
                .padding(horizontal = PjmSpacing.Compact, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(PjmSpacing.Compact))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) scheme.primary else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
            Spacer(Modifier.width(PjmSpacing.Tight))
        }
        if (selected) {
            Icon(
                imageVector = rememberIconPack().actionCheck,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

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
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showClearConfirm by remember { mutableStateOf(false) }
    // 待删除的那条会话：点删除图标先落到这里，弹二次确认。
    // 点一下就真删太危险 —— 会话是用户的聊天记录，删掉无法恢复，
    // 而删除图标就在每一行右侧，误触一次就永久丢失。
    var pendingDelete by remember { mutableStateOf<ChatSessionEntity?>(null) }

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
        if (sessions.isEmpty()) {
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
                items(sessions, key = { it.id }, contentType = { "session" }) { session ->
                    SessionRow(
                        title = session.title,
                        updatedAt = session.updatedAt,
                        active = session.id == currentSessionId,
                        iconPack = iconPack,
                        onClick = {
                            onOpen(session.id)
                            onDismiss()
                        },
                        onDelete = { pendingDelete = session },
                    )
                }
            }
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
    active: Boolean,
    iconPack: IconPack,
    onClick: () -> Unit,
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
                text = formatSessionTime(updatedAt, todayLabel = stringResource(R.string.chat_time_today), yesterdayLabel = stringResource(R.string.chat_time_yesterday)),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
        PjmIconButton(
            icon = iconPack.actionDelete,
            contentDescription = stringResource(R.string.action_delete),
            onClick = onDelete,
        )
    }
}

/**
 * 会话时间：今天只给时刻，更早给日期。
 *
 * 不引 `java.time` 的格式化器：这里只需要「今天 / 昨天 / 月-日」三档，
 * 手写比拖一个 Formatter 进来更省；今天/昨天两档的文案由调用方传入 stringResource，
 * 英文界面下不会再出现写死的中文。默认参数只用于纯逻辑调用与测试。
 */
internal fun formatSessionTime(
    millis: Long,
    todayLabel: String = "今天",
    yesterdayLabel: String = "昨天",
): String {
    if (millis <= 0L) return ""
    val now = java.util.Calendar.getInstance()
    val then =
        java.util.Calendar
            .getInstance()
            .apply { timeInMillis = millis }
    val hour = then.get(java.util.Calendar.HOUR_OF_DAY)
    val minute = then.get(java.util.Calendar.MINUTE)
    val hhmm = "%02d:%02d".format(hour, minute)
    if (isSameDay(now, then)) return "$todayLabel $hhmm"
    now.add(java.util.Calendar.DAY_OF_YEAR, -1)
    if (isSameDay(now, then)) return "$yesterdayLabel $hhmm"
    return "%d-%02d-%02d".format(
        then.get(java.util.Calendar.YEAR),
        then.get(java.util.Calendar.MONTH) + 1,
        then.get(java.util.Calendar.DAY_OF_MONTH),
    )
}

/** 两个时刻是否落在同一天 */
internal fun isSameDay(
    a: java.util.Calendar,
    b: java.util.Calendar,
): Boolean =
    a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) &&
        a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
