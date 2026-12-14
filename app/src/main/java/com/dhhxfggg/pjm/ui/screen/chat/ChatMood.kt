package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 顶栏上的「心情」入口。
 *
 * 只有 AI 真的判断出结果时才出现。没有判断却常驻一个空标签，
 * 会让用户以为「它一直在看我」——而实际上大部分消息都不会被标记。
 */
@Composable
internal fun MoodChip(
    label: String,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = AppShapes.pill,
        color = scheme.primaryContainer,
        modifier = Modifier.clip(AppShapes.pill).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.chat_mood_chip, label),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 显示 AI 对当前语气的判断。
 *
 * 这里没有任何手动输入：判断来自模型，用户能做的只有「知道了」或「清除」。
 * 文案必须说清三件事 —— 是推断、可能错、不会写进记忆。
 */
@Composable
internal fun MoodDialog(
    state: MoodState,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_mood_title),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.chat_mood_close), onClick = onDismiss)
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.chat_mood_clear), onClick = onClear)
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.chat_mood_desc),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Roomy))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = state.label,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(PjmSpacing.Compact))
                Text(
                    text = stringResource(R.string.chat_mood_confidence, (state.confidence * 100).toInt()),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(PjmSpacing.Small))
            Text(
                text = stringResource(R.string.chat_mood_tone, state.tone),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            Text(
                text = stringResource(R.string.chat_mood_ttl),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
        }
    }
}
