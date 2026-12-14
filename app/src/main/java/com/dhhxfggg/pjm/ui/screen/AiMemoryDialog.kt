package com.dhhxfggg.pjm.ui.screen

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidate
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 待确认记忆的审阅弹窗。
 *
 * ### 为什么单独一个弹窗
 * 候选由模型从对话里整理出来，数量受队列上限限制（30 条），
 * 用户需要逐条判断「这是不是真的」。记忆本身的完整列表在独立页里，
 * 不把两件事混在一起。
 *
 * ### 采纳 / 忽略都是逐条的
 * 不做「全部采纳」：这些是模型从对话里猜的，正是最需要一条条看的东西。
 */
@Composable
internal fun MemoryCandidateDialog(
    candidates: List<MemoryCandidate>,
    iconPack: IconPack,
    onApprove: (String) -> Unit,
    onReject: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_memory_candidate_title),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_knowledge_close), onClick = onDismiss)
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.ai_memory_candidate_hint),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            if (candidates.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_memory_candidate_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(PjmSpacing.Hair),
                ) {
                    items(candidates, key = { it.id }) { candidate ->
                        MemoryCandidateRow(
                            candidate = candidate,
                            iconPack = iconPack,
                            onApprove = { onApprove(candidate.id) },
                            onReject = { onReject(candidate.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryCandidateRow(
    candidate: MemoryCandidate,
    iconPack: IconPack,
    onApprove: () -> Unit,
    onReject: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().clip(AppShapes.inner).padding(horizontal = PjmSpacing.Small, vertical = PjmSpacing.Tight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = candidate.text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text =
                    if (candidate.kind == MemoryCandidate.Kind.REFLECTION) {
                        stringResource(R.string.ai_memory_candidate_reflection)
                    } else {
                        stringResource(R.string.ai_memory_candidate_fact)
                    },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
        Spacer(Modifier.width(PjmSpacing.Small))
        Icon(
            imageVector = iconPack.actionCheck,
            contentDescription = stringResource(R.string.ai_memory_candidate_approve),
            tint = scheme.primary,
            modifier = Modifier.size(PjmIconSize.Card).clickable(onClick = onApprove),
        )
        Spacer(Modifier.width(PjmSpacing.Compact))
        Icon(
            imageVector = iconPack.actionClose,
            contentDescription = stringResource(R.string.ai_memory_candidate_reject),
            tint = scheme.onSurfaceVariant,
            modifier = Modifier.size(PjmIconSize.Card).clickable(onClick = onReject),
        )
    }
}
