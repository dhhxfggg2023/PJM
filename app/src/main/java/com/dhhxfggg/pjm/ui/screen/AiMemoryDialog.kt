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
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeDoc
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize

/**
 * 长期记忆的管理弹窗：画像 + 条目列表 + 手动新增。
 *
 * 不做独立页面：条目通常只有几条到几十条，一个可滚动的弹窗足够，
 * 也避免为它新增导航路由（路由是外部契约）。
 */
@Composable
internal fun MemoryManageDialog(
    book: MemoryBook,
    iconPack: IconPack,
    onAdd: (String) -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String, Boolean) -> Unit,
    onSaveProfile: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var profile by remember { mutableStateOf(book.profile) }
    var draft by remember { mutableStateOf("") }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_memory_manage),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_save),
                onClick = {
                    onSaveProfile(profile.trim())
                    onDismiss()
                },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            PjmTextField(
                value = profile,
                onValueChange = { profile = it.take(200) },
                label = stringResource(R.string.ai_memory_profile),
                placeholder = stringResource(R.string.ai_memory_profile_hint),
                singleLine = false,
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            if (book.entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_memory_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(book.entries, key = { it.id }) { entry ->
                        MemoryRow(
                            entry = entry,
                            iconPack = iconPack,
                            onDelete = { onDelete(entry.id) },
                            onTogglePin = { onTogglePin(entry.id, !entry.pinned) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            PjmTextField(
                value = draft,
                onValueChange = { draft = it.take(MemoryEntry.MAX_TEXT_CHARS) },
                label = stringResource(R.string.ai_memory_add),
                placeholder = stringResource(R.string.ai_memory_add_hint),
                singleLine = false,
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            PrimaryActionButton(
                text = stringResource(R.string.ai_memory_add_action),
                enabled = draft.isNotBlank(),
                onClick = {
                    onAdd(draft.trim())
                    draft = ""
                },
            )
        }
    }
}

@Composable
private fun MemoryRow(
    entry: MemoryEntry,
    iconPack: IconPack,
    onDelete: () -> Unit,
    onTogglePin: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().clip(AppShapes.inner).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = iconPack.actionCheck,
            contentDescription = stringResource(if (entry.pinned) R.string.ai_memory_unpin else R.string.ai_memory_pin),
            tint = if (entry.pinned) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(PjmIconSize.Card).clickable(onClick = onTogglePin),
        )
        Spacer(Modifier.width(10.dp))
        Icon(
            imageVector = iconPack.actionDelete,
            contentDescription = stringResource(R.string.ai_memory_delete),
            tint = scheme.onSurfaceVariant,
            modifier = Modifier.size(PjmIconSize.Card).clickable(onClick = onDelete),
        )
    }
}

/**
 * 知识库管理弹窗：资料列表 + 粘贴导入。
 *
 * v1 只支持粘贴文本：文件/网页导入要接 SAF 与正文提取，属于下一刀。
 * 但「学完存起来、以后直接调用」这条链路是完整的 —— 存进去就能被检索到。
 */
@Composable
internal fun KnowledgeManageDialog(
    docs: List<KnowledgeDoc>,
    iconPack: IconPack,
    onAdd: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_knowledge_manage),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (docs.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_knowledge_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(docs, key = { it.id }) { doc ->
                        KnowledgeRow(
                            doc = doc,
                            iconPack = iconPack,
                            onDelete = { onDelete(doc.id) },
                            onToggleEnabled = { onToggleEnabled(doc.id, !doc.enabled) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            PjmTextField(
                value = title,
                onValueChange = { title = it.take(80) },
                label = stringResource(R.string.ai_knowledge_import_title),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            PjmTextField(
                value = body,
                onValueChange = { body = it },
                label = stringResource(R.string.ai_knowledge_import_body),
                singleLine = false,
                minLines = 4,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            PrimaryActionButton(
                text = stringResource(R.string.ai_knowledge_import_action),
                enabled = body.isNotBlank(),
                onClick = {
                    onAdd(title.trim(), body.trim())
                    title = ""
                    body = ""
                },
            )
        }
    }
}

@Composable
private fun KnowledgeRow(
    doc: KnowledgeDoc,
    iconPack: IconPack,
    onDelete: () -> Unit,
    onToggleEnabled: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val meta =
        stringResource(R.string.ai_knowledge_meta, doc.chunkCount, doc.charCount) +
            if (doc.enabled) "" else " · " + stringResource(R.string.ai_knowledge_disabled)
    Row(
        modifier = Modifier.fillMaxWidth().clip(AppShapes.inner).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = doc.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = iconPack.actionCheck,
            contentDescription = stringResource(R.string.ai_knowledge_enable),
            tint = if (doc.enabled) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.size(PjmIconSize.Card).clickable(onClick = onToggleEnabled),
        )
        Spacer(Modifier.width(10.dp))
        Icon(
            imageVector = iconPack.actionDelete,
            contentDescription = stringResource(R.string.ai_knowledge_delete),
            tint = scheme.onSurfaceVariant,
            modifier = Modifier.size(PjmIconSize.Card).clickable(onClick = onDelete),
        )
    }
}
