package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.isEmbeddingModelId
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.IconPack

/**
 * 选一个「后台任务用的模型」。
 *
 * 摘要、记忆整理、心情判断共用这一份：它们都只需要从「档案 · 模型」里挑一个。
 * 各写一遍的话，迟早一处支持停用的档案、另一处忘掉。
 *
 * ### 向量模型的过滤
 * 语义检索需要的是 embedding 模型，不是聊天模型。调用方传 [onlyEmbedding] 后，
 * 列表默认只显示名字像向量模型的条目（见 [isEmbeddingModelId]），并给一个
 * 「显示全部模型」的出口 —— 识别靠模型名，不可能 100% 准确：
 * 用户手动加的、命名不规范的模型仍要能选到，否则功能会变成死路。
 */
@Composable
internal fun TaskModelPickerDialog(
    title: String,
    description: String,
    emptyText: String,
    profiles: List<AiProviderProfile>,
    iconPack: IconPack,
    onPick: (AiProviderProfile, String) -> Unit,
    onDismiss: () -> Unit,
    onlyEmbedding: Boolean = false,
) {
    var showAll by remember { mutableStateOf(false) }
    val choices =
        profiles
            .filter { it.enabled && it.isComplete }
            .flatMap { profile -> profile.models.map { profile to it } }
    val visible =
        if (onlyEmbedding && !showAll) {
            choices.filter { (_, model) -> isEmbeddingModelId(model.id) }
        } else {
            choices
        }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            if (onlyEmbedding) {
                Text(
                    text =
                        if (showAll) {
                            stringResource(R.string.ai_embedding_pick_all_note)
                        } else {
                            stringResource(R.string.ai_embedding_pick_only)
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                TextActionButton(
                    text =
                        stringResource(
                            if (showAll) R.string.ai_embedding_show_only else R.string.ai_embedding_show_all,
                        ),
                    onClick = { showAll = !showAll },
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            if (visible.isEmpty()) {
                Text(
                    text =
                        if (onlyEmbedding && choices.isNotEmpty()) {
                            stringResource(R.string.ai_embedding_pick_none_detected)
                        } else {
                            emptyText
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // 向量选择器多了一段说明和一个切换按钮，列表要相应矮一点，
                // 否则整段内容会超过 PjmAeroDialog 的 420dp 正文上限而被裁掉。
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = if (onlyEmbedding) 240.dp else 320.dp),
                ) {
                    items(visible.size) { index ->
                        val (profile, model) = visible[index]
                        SettingsButton(
                            icon = iconPack.setAi,
                            title = model.label,
                            description = profile.displayName + " · " + model.id,
                            onClick = { onPick(profile, model.id) },
                        )
                    }
                }
            }
        }
    }
}
