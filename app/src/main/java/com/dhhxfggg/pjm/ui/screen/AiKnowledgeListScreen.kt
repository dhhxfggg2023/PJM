package com.dhhxfggg.pjm.ui.screen

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeDoc
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportFailure
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportOutcome
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeLimits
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
import kotlinx.coroutines.delay

/**
 * 知识库的完整管理页。
 *
 * ### 为什么不再用弹窗
 * 资料数量没有硬上限（只受单份上限与索引上限约束），几百份是正常量级。
 * 旧弹窗给列表只有 200dp 高，还没有搜索和筛选；用户要找一份资料，
 * 只能靠滚。整页后列表占满剩余高度，头部固定放统计、搜索、筛选、
 * 排序与导入入口。
 *
 * ### 筛选为什么把「停用」和「截断」分开
 * 停用是用户主动关掉检索；截断是导入时原文不全。两者都要处理，
 * 但处理方式不同：一个要重新启用，一个要重新导入完整版。
 * 混成一个「有问题的资料」筛选，用户分不清该做哪件事。
 */
@Composable
internal fun AiKnowledgeListScreen(
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(KnowledgeFilter.All) }
    var sort by remember { mutableStateOf(KnowledgeSort.Recent) }
    var showImportMenu by remember { mutableStateOf(false) }
    var showPaste by remember { mutableStateOf(false) }
    var showLink by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var fullTextMatches by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var fullTextBusy by remember { mutableStateOf(false) }

    val filePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.importKnowledgeFile(uri)
        }

    val docs = state.knowledgeDocs
    val needle = query.trim()
    // 全文搜索在 IO 上做，输入先防抖；查询一变，旧的 LaunchedEffect 会被取消，
    // 不会出现「后输的字先返回、结果被旧查询覆盖」。
    LaunchedEffect(needle, docs) {
        fullTextMatches = emptyMap()
        if (needle.length < 2) {
            fullTextBusy = false
            return@LaunchedEffect
        }
        fullTextBusy = true
        try {
            delay(350)
            fullTextMatches = viewModel.searchKnowledgeText(needle)
        } finally {
            fullTextBusy = false
        }
    }
    val filtered =
        remember(docs, needle, filter, sort, fullTextMatches) {
            queryKnowledge(docs, needle, filter, sort, fullTextMatches.keys)
        }
    val enabledCount = remember(docs) { docs.count { it.enabled } }
    val totalChars = remember(docs) { docs.sumOf { it.charCount } }
    val filtering = query.isNotBlank() || filter != KnowledgeFilter.All
    val visibleIds = remember(filtered) { filtered.mapTo(HashSet()) { it.id } }
    LaunchedEffect(visibleIds) { selected = selected.intersect(visibleIds) }
    val effectiveSelected = selected.intersect(visibleIds)
    val allVisibleSelected = filtered.isNotEmpty() && effectiveSelected.size == filtered.size

    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.ai_knowledge_stats, docs.size, enabledCount, totalChars),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (docs.isNotEmpty()) {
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
                    label = stringResource(R.string.ai_knowledge_search_label),
                    placeholder = stringResource(R.string.ai_knowledge_search_hint),
                    singleLine = true,
                )
                if (!selectionMode) {
                    Spacer(Modifier.width(PjmSpacing.Small))
                    CompactActionButton(
                        text = stringResource(R.string.ai_knowledge_import_button),
                        icon = iconPack.actionImport,
                        enabled = !state.knowledgeImportBusy,
                        onClick = { showImportMenu = true },
                    )
                }
            }
            Spacer(Modifier.height(PjmSpacing.Small))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                KnowledgeFilter.entries.forEach { option ->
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
                        stringResource(R.string.ai_knowledge_sort_recent),
                        stringResource(R.string.ai_knowledge_sort_title),
                        stringResource(R.string.ai_knowledge_sort_size),
                    ),
                selectedIndex = sort.ordinal,
                onSelect = { sort = KnowledgeSort.entries[it] },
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
                    text =
                        if (fullTextBusy) {
                            stringResource(R.string.ai_knowledge_searching_fulltext)
                        } else {
                            stringResource(R.string.ai_knowledge_match_count, filtered.size)
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = PjmSpacing.Tight),
                )
            }
            KnowledgeImportStatus(busy = state.knowledgeImportBusy, result = state.knowledgeImportResult)
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (filtered.isEmpty()) {
                item(key = "empty") {
                    PjmEmptyState(
                        icon = if (docs.isEmpty()) iconPack.stateEmpty else iconPack.stateSearchEmpty,
                        title =
                            if (docs.isEmpty()) {
                                stringResource(R.string.ai_knowledge_empty)
                            } else {
                                stringResource(R.string.ai_knowledge_no_match)
                            },
                        description =
                            if (docs.isEmpty()) {
                                stringResource(R.string.ai_knowledge_empty_desc)
                            } else {
                                stringResource(R.string.ai_knowledge_no_match_desc)
                            },
                        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small),
                    )
                }
            } else {
                items(filtered, key = { it.id }) { doc ->
                    KnowledgeCard(
                        doc = doc,
                        iconPack = iconPack,
                        snippet = fullTextMatches[doc.id],
                        selectionMode = selectionMode,
                        selected = doc.id in effectiveSelected,
                        onToggleSelected = {
                            selected =
                                if (doc.id in selected) {
                                    selected - doc.id
                                } else {
                                    selected + doc.id
                                }
                        },
                        onToggleEnabled = { viewModel.toggleKnowledge(doc.id, !doc.enabled) },
                        onDelete = { viewModel.deleteKnowledge(doc.id) },
                    )
                }
            }
            item(key = "bottom") { SettingsBottomSpacer() }
        }
    }

    if (showImportMenu) {
        PjmAeroDialog(
            onDismissRequest = { showImportMenu = false },
            title = stringResource(R.string.ai_knowledge_import_menu),
            confirmButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_knowledge_close),
                    onClick = { showImportMenu = false },
                )
            },
        ) {
            Column {
                Text(
                    text = stringResource(R.string.ai_knowledge_import_menu_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = PjmSpacing.Small),
                )
                SettingsButton(
                    icon = iconPack.fileDoc,
                    title = stringResource(R.string.ai_knowledge_import_file_title),
                    onClick = {
                        showImportMenu = false
                        filePicker.launch(KNOWLEDGE_MIME_TYPES)
                    },
                )
                SettingsButton(
                    icon = iconPack.actionExternalLink,
                    title = stringResource(R.string.ai_knowledge_import_link_title),
                    onClick = {
                        showImportMenu = false
                        showLink = true
                    },
                )
                SettingsButton(
                    icon = iconPack.actionCopy,
                    title = stringResource(R.string.ai_knowledge_import_paste_title),
                    onClick = {
                        showImportMenu = false
                        showPaste = true
                    },
                )
            }
        }
    }

    if (showPaste) {
        KnowledgePasteDialog(
            busy = state.knowledgeImportBusy,
            onAdd = { title, body ->
                viewModel.addKnowledge(title, body)
                showPaste = false
            },
            onDismiss = { showPaste = false },
        )
    }

    if (showLink) {
        KnowledgeLinkDialog(
            busy = state.knowledgeImportBusy,
            onImport = { link ->
                viewModel.importKnowledgeUrl(link)
                showLink = false
            },
            onDismiss = { showLink = false },
        )
    }

    if (showDeleteConfirm) {
        LibraryDeleteConfirmDialog(
            title = stringResource(R.string.ai_library_delete_knowledge_confirm_title),
            message = stringResource(R.string.ai_library_delete_knowledge_confirm_desc, effectiveSelected.size),
            confirmText = stringResource(R.string.ai_library_delete_knowledge_confirm_action, effectiveSelected.size),
            onConfirm = {
                viewModel.deleteKnowledgeMany(effectiveSelected)
                selected = emptySet()
                selectionMode = false
                showDeleteConfirm = false
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }
}

private fun KnowledgeFilter.labelRes(): Int =
    when (this) {
        KnowledgeFilter.All -> R.string.ai_knowledge_filter_all
        KnowledgeFilter.Enabled -> R.string.ai_knowledge_filter_enabled
        KnowledgeFilter.Disabled -> R.string.ai_knowledge_filter_disabled
        KnowledgeFilter.Truncated -> R.string.ai_knowledge_filter_truncated
    }

@Composable
private fun KnowledgeCard(
    doc: KnowledgeDoc,
    iconPack: com.dhhxfggg.pjm.ui.theme.IconPack,
    snippet: String?,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelected: () -> Unit,
    onToggleEnabled: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val meta =
        listOfNotNull(
            knowledgeSourceLabel(doc.source),
            stringResource(R.string.ai_knowledge_meta, doc.chunkCount, doc.charCount),
            if (doc.truncated) stringResource(R.string.ai_knowledge_truncated) else null,
            if (doc.enabled) null else stringResource(R.string.ai_knowledge_disabled),
        ).joinToString(" · ")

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
                    doc.enabled -> scheme.outlineVariant
                    else -> scheme.error.copy(alpha = 0.35f)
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
                    text = doc.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!snippet.isNullOrBlank()) {
                    Text(
                        text = snippet,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.9f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = PjmSpacing.Micro),
                    )
                }
            }
            if (!selectionMode) {
                PjmIconButton(
                    icon = iconPack.actionCheck,
                    contentDescription = stringResource(R.string.ai_knowledge_enable),
                    onClick = onToggleEnabled,
                    tint = if (doc.enabled) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.4f),
                    containerSize = 44.dp,
                    iconSize = PjmIconSize.Row,
                )
                PjmIconButton(
                    icon = iconPack.actionDelete,
                    contentDescription = stringResource(R.string.ai_knowledge_delete),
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
private fun knowledgeSourceLabel(source: String): String =
    when (source) {
        "file" -> stringResource(R.string.ai_knowledge_source_file)
        "url" -> stringResource(R.string.ai_knowledge_source_url)
        else -> stringResource(R.string.ai_knowledge_source_text)
    }

@Composable
private fun KnowledgePasteDialog(
    busy: Boolean,
    onAdd: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_knowledge_import_paste_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_knowledge_import_action),
                enabled = body.isNotBlank() && !busy,
                onClick = { onAdd(title.trim(), body.trim()) },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            PjmTextField(
                value = title,
                onValueChange = { title = it.take(80) },
                label = stringResource(R.string.ai_knowledge_import_title),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(PjmSpacing.Small))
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
    }
}

@Composable
private fun KnowledgeLinkDialog(
    busy: Boolean,
    onImport: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var link by remember { mutableStateOf("") }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_knowledge_import_link_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_knowledge_link_action),
                enabled = link.isNotBlank() && !busy,
                onClick = { onImport(link.trim()) },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            PjmTextField(
                value = link,
                onValueChange = { link = it.take(2_000) },
                label = stringResource(R.string.ai_knowledge_link_label),
                placeholder = stringResource(R.string.ai_knowledge_link_hint),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            Text(
                text = stringResource(R.string.ai_knowledge_link_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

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
        modifier = Modifier.padding(top = PjmSpacing.Tight),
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

/**
 * 「从文件导入」时系统选择器允许的类型。
 *
 * ### 为什么这么列
 *  - 以 text 开头的 MIME（text/plain、text/html、text/markdown…）：txt / md / html / csv；
 *  - epub / docx / odt / rtf / mobi 各自有标准 MIME；
 *  - **application/octet-stream 必须留着**：国内不少文件管理器把 epub、mobi
 *    报成这个通用类型，去掉之后用户在列表里根本看不到自己的书。
 *    多放进来没有风险 —— 真正能不能读由 KnowledgeImporter 按扩展名判断，
 *    读不了会说清是哪一种读不了。
 */
private val KNOWLEDGE_MIME_TYPES =
    arrayOf(
        "text/*",
        "application/epub+zip",
        "application/pdf",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.oasis.opendocument.text",
        "application/rtf",
        "application/x-mobipocket-ebook",
        "application/octet-stream",
    )
