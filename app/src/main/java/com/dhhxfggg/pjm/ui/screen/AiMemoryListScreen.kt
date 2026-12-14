package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.ui.component.CheckboxTone
import com.dhhxfggg.pjm.ui.component.CompactActionButton
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCheckbox
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmSegmented
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

/**
 * 记忆的完整管理页。
 *
 * ### 为什么从弹窗改成整页
 * 记忆上限 500 条。旧弹窗只给列表 260dp 高，一屏五六行，
 * 既没有搜索也没有筛选 —— 条目一多，用户只能盲滚。
 * 整页把列表交给 LazyColumn（只组合可见行），头部固定放统计、
 * 搜索、筛选和排序，滚动时这些入口不会跟着消失。
 *
 * ### 置顶为什么永远排最前
 * 它是用户对「哪条更重要」的唯一明确信号。任何排序都不能把置顶项
 * 压到后面，否则用户设了置顶却看不到它，会以为置顶没生效。
 */
@Composable
internal fun AiMemoryListScreen(
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(MemoryFilter.All) }
    var sort by remember { mutableStateOf(MemorySort.Recent) }
    var showAdd by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val book = state.memoryBook
    val entries = book.entries
    val filtered = remember(entries, query, filter, sort) { queryMemories(entries, query, filter, sort) }
    val pinnedCount = remember(entries) { entries.count { it.pinned } }
    val usedCount = remember(entries) { entries.count { it.useCount > 0 } }
    val filtering = query.isNotBlank() || filter != MemoryFilter.All
    val visibleIds = remember(filtered) { filtered.mapTo(HashSet()) { it.id } }
    // 筛选变了就丢掉不可见的选中项：删除只能作用于当前看到的结果，
    // 否则用户换了筛选后按删除，会连带删掉屏幕上根本没出现的条目。
    LaunchedEffect(visibleIds) { selected = selected.intersect(visibleIds) }
    val effectiveSelected = selected.intersect(visibleIds)
    val allVisibleSelected = filtered.isNotEmpty() && effectiveSelected.size == filtered.size

    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.ai_memory_stats, entries.size, pinnedCount, usedCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (entries.isNotEmpty()) {
                    TextActionButton(
                        text =
                            stringResource(
                                if (selectionMode) R.string.ai_library_done else R.string.ai_library_select,
                            ),
                        icon = if (selectionMode) iconPack.actionCheck else iconPack.actionSelectAll,
                        onClick = {
                            selectionMode = !selectionMode
                            if (!selectionMode) selected = emptySet()
                        },
                    )
                }
            }
            Spacer(Modifier.height(PjmSpacing.Small))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PjmTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    label = stringResource(R.string.ai_memory_search_label),
                    placeholder = stringResource(R.string.ai_memory_search_hint),
                    singleLine = true,
                )
                if (!selectionMode) {
                    Spacer(Modifier.width(PjmSpacing.Small))
                    CompactActionButton(
                        text = stringResource(R.string.ai_memory_add_action),
                        icon = iconPack.actionPlus,
                        onClick = { showAdd = true },
                    )
                }
            }
            Spacer(Modifier.height(PjmSpacing.Small))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                MemoryFilter.entries.forEach { option ->
                    PjmChip(
                        selected = filter == option,
                        onClick = { filter = option },
                        label = stringResource(option.labelRes()),
                        modifier = Modifier.padding(end = PjmSpacing.Small),
                    )
                }
            }
            Spacer(Modifier.height(PjmSpacing.Tight))
            PjmSegmented(
                options =
                    listOf(
                        stringResource(R.string.ai_memory_sort_recent),
                        stringResource(R.string.ai_memory_sort_importance),
                        stringResource(R.string.ai_memory_sort_usage),
                    ),
                selectedIndex = sort.ordinal,
                onSelect = { sort = MemorySort.entries[it] },
            )
            if (selectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.ai_library_selected_count, effectiveSelected.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    TextActionButton(
                        text =
                            stringResource(
                                if (allVisibleSelected) {
                                    R.string.ai_library_deselect_all
                                } else {
                                    R.string.ai_library_select_all_visible
                                },
                            ),
                        icon = iconPack.actionSelectAll,
                        onClick = {
                            selected =
                                if (allVisibleSelected) {
                                    selected - visibleIds
                                } else {
                                    selected + visibleIds
                                }
                        },
                    )
                    DangerActionButton(
                        text = stringResource(R.string.ai_library_delete),
                        icon = iconPack.actionDelete,
                        enabled = effectiveSelected.isNotEmpty(),
                        onClick = { showDeleteConfirm = true },
                    )
                }
            }
            if (filtering) {
                Text(
                    text = stringResource(R.string.ai_memory_match_count, filtered.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = PjmSpacing.Tight),
                )
            }
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (filtered.isEmpty()) {
                item(key = "empty") {
                    PjmEmptyState(
                        icon = if (entries.isEmpty()) iconPack.stateEmpty else iconPack.stateSearchEmpty,
                        title =
                            if (entries.isEmpty()) {
                                stringResource(R.string.ai_memory_empty)
                            } else {
                                stringResource(R.string.ai_memory_no_match)
                            },
                        description =
                            if (entries.isEmpty()) {
                                stringResource(R.string.ai_memory_empty_desc)
                            } else {
                                stringResource(R.string.ai_memory_no_match_desc)
                            },
                        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small),
                    )
                }
            } else {
                items(filtered, key = { it.id }) { entry ->
                    MemoryCard(
                        entry = entry,
                        iconPack = iconPack,
                        selectionMode = selectionMode,
                        selected = entry.id in effectiveSelected,
                        onToggleSelected = {
                            selected =
                                if (entry.id in selected) {
                                    selected - entry.id
                                } else {
                                    selected + entry.id
                                }
                        },
                        onTogglePin = { viewModel.toggleMemoryPin(entry.id, !entry.pinned) },
                        onDelete = { viewModel.deleteMemory(entry.id) },
                    )
                }
            }
            item(key = "bottom") { SettingsBottomSpacer() }
        }
    }

    if (showAdd) {
        AddMemoryDialog(
            onAdd = {
                viewModel.addMemory(it)
                showAdd = false
            },
            onDismiss = { showAdd = false },
        )
    }

    if (showDeleteConfirm) {
        LibraryDeleteConfirmDialog(
            title = stringResource(R.string.ai_library_delete_memory_confirm_title),
            message = stringResource(R.string.ai_library_delete_memory_confirm_desc, effectiveSelected.size),
            confirmText = stringResource(R.string.ai_library_delete_memory_confirm_action, effectiveSelected.size),
            onConfirm = {
                viewModel.deleteMemories(effectiveSelected)
                selected = emptySet()
                selectionMode = false
                showDeleteConfirm = false
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }
}

private fun MemoryFilter.labelRes(): Int =
    when (this) {
        MemoryFilter.All -> R.string.ai_memory_filter_all
        MemoryFilter.Pinned -> R.string.ai_memory_filter_pinned
        MemoryFilter.Used -> R.string.ai_memory_filter_used
    }

@Composable
private fun MemoryCard(
    entry: MemoryEntry,
    iconPack: com.dhhxfggg.pjm.ui.theme.IconPack,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelected: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val meta =
        buildList {
            add(stringResource(R.string.ai_memory_meta_importance, entry.importance))
            if (entry.pinned) add(stringResource(R.string.ai_memory_meta_pinned))
            if (entry.useCount > 0) add(stringResource(R.string.ai_memory_meta_used, entry.useCount))
        }.joinToString(" · ")

    Card(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair)
                .clickable(enabled = selectionMode, onClick = onToggleSelected),
        colors = CardDefaults.cardColors(containerColor = scheme.surface.copy(alpha = 0.86f)),
        border =
            BorderStroke(
                0.5.dp,
                when {
                    selectionMode && selected -> scheme.primary
                    selectionMode -> scheme.outlineVariant
                    entry.pinned -> scheme.primary.copy(alpha = 0.45f)
                    else -> scheme.outlineVariant
                },
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = PjmSpacing.Roomy, top = PjmSpacing.Small, bottom = PjmSpacing.Small, end = PjmSpacing.Micro),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                PjmCheckbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelected() },
                    tone = CheckboxTone.Danger,
                )
                Spacer(Modifier.width(PjmSpacing.Small))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.text,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1,
                )
            }
            if (!selectionMode) {
                PjmIconButton(
                    icon = iconPack.actionBookmark,
                    contentDescription = stringResource(if (entry.pinned) R.string.ai_memory_unpin else R.string.ai_memory_pin),
                    onClick = onTogglePin,
                    tint = if (entry.pinned) scheme.primary else null,
                    containerSize = 44.dp,
                    iconSize = PjmIconSize.Row,
                )
                PjmIconButton(
                    icon = iconPack.actionDelete,
                    contentDescription = stringResource(R.string.ai_memory_delete),
                    onClick = onDelete,
                    danger = true,
                    containerSize = 44.dp,
                    iconSize = PjmIconSize.Row,
                )
            }
        }
    }
}

@Composable
private fun AddMemoryDialog(
    onAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_memory_add),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_memory_add_action),
                enabled = draft.isNotBlank(),
                onClick = { onAdd(draft.trim()) },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        PjmTextField(
            value = draft,
            onValueChange = { draft = it.take(MemoryEntry.MAX_TEXT_CHARS) },
            label = stringResource(R.string.ai_memory_add),
            placeholder = stringResource(R.string.ai_memory_add_hint),
            singleLine = false,
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
