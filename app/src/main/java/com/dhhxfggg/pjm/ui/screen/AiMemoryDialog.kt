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
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportFailure
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportOutcome
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeLimits
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidate
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.ui.component.CompactActionButton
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
 * 待确认记忆的审阅弹窗。
 *
 * ### 为什么单独一个弹窗
 * 记忆管理弹窗里已经有画像、条目列表、新增框三块。再塞一个候选列表，
 * 正文会超出现有的高度上限，最后几行被裁掉 —— 用户看不到，也就不会处理。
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
            Spacer(Modifier.height(10.dp))
            if (candidates.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_memory_candidate_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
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
        modifier = Modifier.fillMaxWidth().clip(AppShapes.inner).padding(horizontal = 8.dp, vertical = 6.dp),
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
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = iconPack.actionCheck,
            contentDescription = stringResource(R.string.ai_memory_candidate_approve),
            tint = scheme.primary,
            modifier = Modifier.size(PjmIconSize.Card).clickable(onClick = onApprove),
        )
        Spacer(Modifier.width(10.dp))
        Icon(
            imageVector = iconPack.actionClose,
            contentDescription = stringResource(R.string.ai_memory_candidate_reject),
            tint = scheme.onSurfaceVariant,
            modifier = Modifier.size(PjmIconSize.Card).clickable(onClick = onReject),
        )
    }
}

/**
 * 知识库管理弹窗：资料列表 + 三种导入方式（文件 / 链接 / 粘贴）。
 *
 * ### 为什么是同一个弹窗里的三步，而不是三个弹窗
 * 三步共用同一份资料列表，用户随时要能看到「现在库里有什么」。
 * 但弹窗正文区是限高的（见 PjmAeroDialog），列表、粘贴框、链接框不能同时出现 ——
 * 一次只展示一件事，底部按钮跟着当前步骤变。
 *
 * ### 文件导入为什么不在弹窗里等
 * 系统文件选择器是另一个界面，弹窗会退到它后面。这里只负责发起
 * （[onImportFile]），进度与结果由状态层回填到列表上方的状态行。
 *
 * ### 部分失败没有提示的原因
 * 失败文案只说「下一步该干什么」：换个格式 / 换个链接 / 检查网络。
 * 把「BookLoadFailure.CORRUPTED」这种内部枚举摆到用户面前，等于把判断的责任推回去。
 */
@Composable
internal fun KnowledgeManageDialog(
    docs: List<KnowledgeDoc>,
    busy: Boolean,
    result: KnowledgeImportOutcome?,
    iconPack: IconPack,
    onAdd: (String, String) -> Unit,
    onImportFile: () -> Unit,
    onImportUrl: (String) -> Unit,
    onDelete: (String) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var step by remember { mutableStateOf(KnowledgeStep.List) }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }

    // 返回按钮只在非列表步骤出现：列表步骤的出口是底部「关闭」
    val backButton: (@Composable () -> Unit)? =
        if (step == KnowledgeStep.List) {
            null
        } else {
            {
                TextActionButton(
                    text = stringResource(R.string.ai_knowledge_back),
                    onClick = { step = KnowledgeStep.List },
                )
            }
        }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_knowledge_manage),
        confirmButton = {
            when (step) {
                KnowledgeStep.List ->
                    TextActionButton(
                        text = stringResource(R.string.ai_knowledge_close),
                        onClick = onDismiss,
                    )
                KnowledgeStep.Paste ->
                    PrimaryActionButton(
                        text = stringResource(R.string.ai_knowledge_import_action),
                        enabled = body.isNotBlank() && !busy,
                        onClick = {
                            onAdd(title.trim(), body.trim())
                            title = ""
                            body = ""
                            step = KnowledgeStep.List
                        },
                    )
                KnowledgeStep.Link ->
                    PrimaryActionButton(
                        text = stringResource(R.string.ai_knowledge_link_action),
                        enabled = link.isNotBlank() && !busy,
                        onClick = {
                            onImportUrl(link.trim())
                            link = ""
                            step = KnowledgeStep.List
                        },
                    )
            }
        },
        dismissButton = backButton,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            when (step) {
                KnowledgeStep.List -> {
                    if (docs.isEmpty()) {
                        Text(
                            text = stringResource(R.string.ai_knowledge_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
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
                    Spacer(Modifier.height(10.dp))
                    KnowledgeImportStatus(busy = busy, result = result)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactActionButton(
                            text = stringResource(R.string.ai_knowledge_import_file),
                            icon = iconPack.fileDoc,
                            enabled = !busy,
                            onClick = onImportFile,
                        )
                        CompactActionButton(
                            text = stringResource(R.string.ai_knowledge_import_link),
                            icon = iconPack.actionExternalLink,
                            enabled = !busy,
                            onClick = { step = KnowledgeStep.Link },
                        )
                        CompactActionButton(
                            text = stringResource(R.string.ai_knowledge_import_paste),
                            icon = iconPack.actionCopy,
                            enabled = !busy,
                            onClick = { step = KnowledgeStep.Paste },
                        )
                    }
                }

                KnowledgeStep.Paste -> {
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
                        minLines = 5,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                KnowledgeStep.Link -> {
                    PjmTextField(
                        value = link,
                        onValueChange = { link = it.take(2_000) },
                        label = stringResource(R.string.ai_knowledge_link_label),
                        placeholder = stringResource(R.string.ai_knowledge_link_hint),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.ai_knowledge_link_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 弹窗当前在哪一步 */
private enum class KnowledgeStep { List, Paste, Link }

/**
 * 导入状态行。
 *
 * 「正在导入」也要显示：解析一本书可能好几秒，没有反馈时用户会以为点了没反应，
 * 然后再点一次 —— 于是同一份资料进库两遍。
 */
@Composable
private fun KnowledgeImportStatus(
    busy: Boolean,
    result: KnowledgeImportOutcome?,
) {
    val scheme = MaterialTheme.colorScheme
    val text =
        when {
            busy -> stringResource(R.string.ai_knowledge_importing)
            result is KnowledgeImportOutcome.Success ->
                if (result.truncated) {
                    stringResource(R.string.ai_knowledge_imported_truncated, result.doc.title, KnowledgeLimits.MAX_CHARS)
                } else {
                    stringResource(R.string.ai_knowledge_imported, result.doc.title)
                }
            result is KnowledgeImportOutcome.Failure -> result.failureText()
            else -> null
        }
    if (text == null) return
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (result is KnowledgeImportOutcome.Failure) scheme.error else scheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

/** 失败分类 → 一句能指导下一步的话 */
@Composable
private fun KnowledgeImportOutcome.Failure.failureText(): String =
    when (reason) {
        KnowledgeImportFailure.BAD_URL -> stringResource(R.string.ai_knowledge_fail_bad_url)
        KnowledgeImportFailure.UNSUPPORTED_FORMAT -> stringResource(R.string.ai_knowledge_fail_unsupported)
        KnowledgeImportFailure.DRM -> stringResource(R.string.ai_knowledge_fail_drm)
        KnowledgeImportFailure.FIXED_LAYOUT -> stringResource(R.string.ai_knowledge_fail_fixed)
        KnowledgeImportFailure.CORRUPTED -> stringResource(R.string.ai_knowledge_fail_corrupted)
        KnowledgeImportFailure.EMPTY -> stringResource(R.string.ai_knowledge_fail_empty)
        KnowledgeImportFailure.UNREADABLE -> stringResource(R.string.ai_knowledge_fail_unreadable)
        KnowledgeImportFailure.TOO_LARGE -> stringResource(R.string.ai_knowledge_fail_too_large)
        // 网络失败带一句技术细节才有用：401 / 403 / DNS 失败，用户能据此判断是不是要换链接
        KnowledgeImportFailure.NETWORK ->
            if (detail.isNullOrBlank()) {
                stringResource(R.string.ai_knowledge_fail_network)
            } else {
                stringResource(R.string.ai_knowledge_fail_network_detail, detail)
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
    // 三段信息各自独立：「几块几千字」「是否截断」「是否停用」。
    // 截断必须一直显示 —— 它是「这本书不全」的唯一提示，只在下一次导入时才说就太晚了。
    val meta =
        listOfNotNull(
            stringResource(R.string.ai_knowledge_meta, doc.chunkCount, doc.charCount),
            if (doc.truncated) stringResource(R.string.ai_knowledge_truncated) else null,
            if (doc.enabled) null else stringResource(R.string.ai_knowledge_disabled),
        ).joinToString(" · ")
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
