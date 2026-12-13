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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.mood.MoodSignal
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize

/**
 * 顶栏上的「此刻状态」入口。
 *
 * 不做成输入框上方常驻的一行：聊天页的纵向空间要留给消息，
 * 而状态是**偶尔设置一次**的东西。放在顶栏一行小标签上，
 * 至少用户想找的时候能看见它；有生效项时把数量写出来。
 */
@Composable
internal fun MoodChip(
    count: Int,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val active = count > 0
    Surface(
        shape = AppShapes.pill,
        color = if (active) scheme.primaryContainer else scheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.clip(AppShapes.pill).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text =
                    if (active) {
                        stringResource(R.string.chat_mood_chip_active, count)
                    } else {
                        stringResource(R.string.chat_mood_chip)
                    },
                style = MaterialTheme.typography.labelSmall,
                color = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * 设置「此刻状态」：预置项点一下切换，也可以自己写一句。
 *
 * 弹窗只负责写；注入发生在 [com.dhhxfggg.pjm.domain.ai.ChatService] 装配请求时。
 * 这里不出现「AI 觉得你……」这类推断 —— 状态全部来自用户自己。
 */
@Composable
internal fun MoodDialog(
    signals: List<MoodSignal>,
    iconPack: IconPack,
    onToggle: (String) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var draft by remember { mutableStateOf("") }
    val presets =
        listOf(
            stringResource(R.string.chat_mood_preset_care),
            stringResource(R.string.chat_mood_preset_brief),
            stringResource(R.string.chat_mood_preset_slow),
            stringResource(R.string.chat_mood_preset_nojoke),
        )
    val activeTexts = signals.map { it.text }.toSet()

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_mood_title),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
        dismissButton =
            if (signals.isEmpty()) {
                null
            } else {
                {
                    TextActionButton(
                        text = stringResource(R.string.chat_mood_clear),
                        onClick = onClear,
                    )
                }
            },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.chat_mood_desc),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            if (signals.isEmpty()) {
                Text(
                    text = stringResource(R.string.chat_mood_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                // 自己写的那几句没有预置行可对应，必须单独列出来；
                // 预置项也在下面有一行（带勾），不在这里重复。
                val custom = signals.filterNot { it.text in presets }
                if (custom.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp),
                    ) {
                        items(custom, key = { it.id }) { signal ->
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(AppShapes.inner)
                                        .clickable { onRemove(signal.id) }
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = signal.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.width(8.dp))
                                Icon(
                                    imageVector = iconPack.actionClose,
                                    contentDescription = stringResource(R.string.chat_mood_remove),
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(PjmIconSize.Card),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
            presets.forEach { preset ->
                val on = preset in activeTexts
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(AppShapes.inner)
                            .clickable { onToggle(preset) }
                            .padding(horizontal = 8.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (on) iconPack.actionCheck else iconPack.actionPlus,
                        contentDescription = null,
                        tint = if (on) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(PjmIconSize.Card),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = preset,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            PjmTextField(
                value = draft,
                onValueChange = { draft = it.take(MoodSignal.MAX_TEXT_CHARS) },
                label = stringResource(R.string.chat_mood_custom_label),
                placeholder = stringResource(R.string.chat_mood_custom_hint),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            PrimaryActionButton(
                text = stringResource(R.string.chat_mood_add),
                enabled = draft.isNotBlank(),
                onClick = {
                    val text = draft.trim()
                    if (text.isNotEmpty()) onAdd(text)
                    draft = ""
                },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.chat_mood_limit),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
    }
}
