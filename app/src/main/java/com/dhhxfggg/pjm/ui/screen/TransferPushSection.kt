package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.transfer.PushScopePolicy
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PagerArrowButton
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmSegmented
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.controlOutline
import com.dhhxfggg.pjm.ui.viewmodel.TransferUiState
import com.dhhxfggg.pjm.ui.viewmodel.TransferViewModel

internal fun pushCategoryLabelRes(category: String): Int =
    when (category) {
        "images" -> R.string.cat_short_images
        "videos" -> R.string.cat_short_videos
        "bili_videos" -> R.string.cat_chip_bili
        "audios" -> R.string.cat_short_audios
        "texts" -> R.string.cat_short_texts
        "pjm" -> R.string.cat_short_pjm
        else -> R.string.cat_short_others
    }

@Composable
internal fun TransferPushSection(
    state: TransferUiState,
    viewModel: TransferViewModel,
    showFooter: Boolean = true,
) {
    val task = state.push ?: state.task
    val summary = state.pushSummary
    Column(Modifier.fillMaxWidth().padding(top = PjmSpacing.Tight)) {
        // 1. 发送分类：显式每行 4 列等宽 Row，避免 FlowRow weight 在第二行不足 4 个时宽度不一
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.transfer_push_cat_title) + " · " + state.selectedPushCategories.size + "/" + PushScopePolicy.ALL_CATEGORIES.size,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextActionButton(
                text = stringResource(R.string.transfer_push_select_all_cats),
                onClick = { viewModel.selectAllPushCategories() },
            )
        }
        PushScopePolicy.ALL_CATEGORIES.chunked(4).forEach { rowCats ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
            ) {
                rowCats.forEach { cat ->
                    PjmChip(
                        selected = cat in state.selectedPushCategories,
                        onClick = { viewModel.togglePushCategory(cat) },
                        label = stringResource(pushCategoryLabelRes(cat)),
                        modifier = Modifier.weight(1f),
                        enabled = task?.active != true,
                    )
                }
                repeat(4 - rowCats.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (state.selectedPushCategories.isEmpty()) {
            PushHintText(stringResource(R.string.transfer_push_need_cats_hint), isWarning = true)
        }

        // 2. 显式「全部日期 / 按日期选」
        val modes = listOf(stringResource(R.string.transfer_push_scope_all), stringResource(R.string.transfer_push_scope_selected))
        PjmSegmented(
            options = modes,
            selectedIndex = if (state.pushDateMode == PushScopePolicy.DateMode.ALL) 0 else 1,
            onSelect = { idx ->
                viewModel.setPushDateMode(if (idx == 0) PushScopePolicy.DateMode.ALL else PushScopePolicy.DateMode.SELECTED)
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Tight),
            enabled = task?.active != true,
        )

        if (state.pushDateMode == PushScopePolicy.DateMode.ALL) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (state.dates.isEmpty()) {
                        stringResource(R.string.transfer_push_block_empty_scope)
                    } else {
                        stringResource(R.string.transfer_push_days_with_records, state.dates.size)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(
                    text = stringResource(R.string.transfer_refresh_dates),
                    onClick = { viewModel.refreshDates() },
                )
            }
        } else {
            PushDatePicker(state = state, viewModel = viewModel)
        }
    }

    if (showFooter) {
        if (task != null) {
            PushProgressCard(
                state = state,
                active = task.active,
                done = task.done,
                total = task.total,
                bytes = task.bytes,
                speed = task.speed,
                avgSpeed = task.avgSpeed,
                skipped = task.skipped,
                failed = task.failed,
                error = task.error,
                onShowFailed = { viewModel.refreshDates() },
            )
        }
        TransferPushActionBar(state = state, viewModel = viewModel, modifier = Modifier.padding(horizontal = PjmSpacing.Normal))
    } else if (task != null) {
        TransferPushProgressBlock(state = state, task = task)
    }
}

@Composable
internal fun TransferPushActionBar(
    state: TransferUiState,
    viewModel: TransferViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val dryRun =
        remember(viewModel) {
            com.dhhxfggg.pjm.ui.viewmodel.TransferDryRunController(
                context = context.applicationContext,
                client = viewModel.pcClientForDryRun(),
                dao = viewModel.transferDaoForDryRun(),
                identityStore = viewModel.identityStoreForDryRun(),
                scope = viewModel.dryRunScope(),
            )
        }

    var showPushConfirm by remember { mutableStateOf(false) }
    val task = state.push ?: state.task
    val summary = state.pushSummary
    val canStart = summary?.canStart == true && state.pcOnline && !state.checking && task?.active != true
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Small)) {
            val lineText =
                when {
                    task?.active == true || canStart -> {
                        if (summary == null) {
                            ""
                        } else {
                            val catsText = if (summary.categoryCount >= PushScopePolicy.ALL_CATEGORIES.size) stringResource(R.string.transfer_push_summary_all_cats, summary.categoryCount) else stringResource(R.string.transfer_push_summary_some_cats, summary.categoryCount)
                            val datesText = if (summary.isAllDates) stringResource(R.string.transfer_push_summary_all_days) else stringResource(R.string.transfer_push_summary_days_fmt, summary.dateCount)
                            stringResource(R.string.transfer_push_summary_line, catsText, datesText, summary.fileCount, FileUtils.formatFileSize(summary.totalBytes))
                        }
                    }
                    state.checking -> ""
                    !state.pcOnline -> stringResource(R.string.transfer_push_block_pc_offline)
                    state.selectedPushCategories.isEmpty() -> stringResource(R.string.transfer_push_need_cats_hint)
                    state.pushDateMode != PushScopePolicy.DateMode.ALL && state.selectedDates.isEmpty() -> stringResource(R.string.transfer_push_need_dates_hint)
                    else -> stringResource(R.string.transfer_push_block_empty_scope)
                }
            if (lineText.isNotBlank()) {
                Text(
                    text = lineText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (canStart && summary != null && summary.fileCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = PjmSpacing.Tight),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
            ) {
                PrimaryActionButton(
                    text = stringResource(if (task?.active == true) R.string.transfer_in_progress else R.string.transfer_start_push),
                    enabled = canStart,
                    modifier = Modifier.weight(1f),
                    onClick = { showPushConfirm = true },
                )
                if (task?.active == true) {
                    TonalActionButton(text = stringResource(R.string.transfer_stop), onClick = { viewModel.stopPush() })
                }
            }
        }
    }
    if (showPushConfirm && summary != null) {
        // 旧版 PJM-Link 无 /api/pc/diff 时平滑降级到此确认弹窗，直接开始传输
        if (dryRun.summary.value?.supported == false || state.pcRoot.isBlank()) {
            TransferPushConfirmDialog(
                summary = summary,
                pcRoot = state.pcRoot,
                pcFree = state.pcFree,
                onDismiss = { showPushConfirm = false },
                onConfirm = {
                    showPushConfirm = false
                    viewModel.startPushCurrent()
                },
            )
        }
        if (dryRun.summary.value?.supported != false && state.pcRoot.isNotBlank()) {
            TransferDryRunDialog(
                summary = dryRun.summary.value,
                onPreview = {
                    dryRun.preview(
                        categories = PushScopePolicy.normalizeCategories(state.selectedPushCategories),
                        dates = PushScopePolicy.effectiveDates(state.pushDateMode, state.selectedDates),
                        pcFreeBytes = state.pcFree,
                        onMessage = { msg: String -> viewModel.showMessage(msg) },
                    )
                },
                onDismiss = { showPushConfirm = false },
                onConfirm = {
                    showPushConfirm = false
                    viewModel.startPushCurrent()
                },
            )
        }
    }
}

@Composable
private fun TransferPushProgressBlock(
    state: TransferUiState,
    task: com.dhhxfggg.pjm.domain.transfer.PcTask?,
) {
    var showFailedDialog by remember { mutableStateOf(false) }
    task?.let { t ->
        PushProgressCard(
            state = state,
            active = t.active,
            done = t.done,
            total = t.total,
            bytes = t.bytes,
            speed = t.speed,
            avgSpeed = t.avgSpeed,
            skipped = t.skipped,
            failed = t.failed,
            error = t.error,
            onShowFailed = { showFailedDialog = true },
        )
    }
    if (showFailedDialog) {
        PushFailedListDialog(items = state.pushFailedItems, onDismiss = { showFailedDialog = false })
    }
}

@Composable
private fun PushHintText(
    text: String,
    isWarning: Boolean = false,
) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
    )
}

@Composable
private fun PushDatePicker(
    state: TransferUiState,
    viewModel: TransferViewModel,
) {
    val months = remember(state.dates) { PushScopePolicy.monthsOf(state.dates) }
    var monthIdx by remember(months) { mutableIntStateOf(0) }
    val safeIdx = monthIdx.coerceIn(0, (months.size - 1).coerceAtLeast(0))
    val month = months.getOrNull(safeIdx)
    val monthDays = remember(state.dates, month) { if (month == null) emptyList() else state.dates.filter { it.startsWith(month) } }
    val monthAllSelected = monthDays.isNotEmpty() && monthDays.all { it in state.selectedDates }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextActionButton(
                text = stringResource(R.string.transfer_push_select_recent7),
                onClick = { viewModel.addRecentDays(7) },
            )
            TextActionButton(
                text = stringResource(R.string.transfer_push_select_recent30),
                onClick = { viewModel.addRecentDays(30) },
            )
            if (state.selectedDates.isNotEmpty()) {
                TextActionButton(
                    text = stringResource(R.string.transfer_clear),
                    onClick = { viewModel.clearDates() },
                )
            }
            Spacer(Modifier.weight(1f))
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Micro),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PagerArrowButton(
                forward = false,
                enabled = safeIdx < months.size - 1,
                onClick = { if (safeIdx < months.size - 1) monthIdx = safeIdx + 1 },
            )
            Text(
                monthTitle(month),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            PagerArrowButton(
                forward = true,
                enabled = safeIdx > 0,
                onClick = { if (safeIdx > 0) monthIdx = safeIdx - 1 },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.transfer_selected_days, state.selectedDates.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextActionButton(
                text = stringResource(if (monthAllSelected) R.string.transfer_month_clear else R.string.transfer_month_select),
                onClick = { viewModel.toggleDates(monthDays) },
            )
        }
        monthDays.chunked(3).forEach { rowDays ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Micro),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
            ) {
                rowDays.forEach { day ->
                    val selected = day in state.selectedDates
                    val detail = viewModel.daySummaryForCategories(day, state.selectedPushCategories)
                    DayCard(
                        selected = selected,
                        title = day.substring(5),
                        subtitle = detail.first.toString() + " · " + compactBytes(detail.second),
                        onClick = { viewModel.toggleDate(day) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(3 - rowDays.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (state.selectedDates.isEmpty()) {
            PushHintText(stringResource(R.string.transfer_push_need_dates_hint))
        }
    }
}

@Composable
private fun DayCard(
    selected: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = if (selected) scheme.primary else scheme.surface
    val fg = if (selected) scheme.onPrimary else scheme.onSurface
    val subFg = if (selected) scheme.onPrimary.copy(alpha = 0.9f) else scheme.onSurfaceVariant
    val border = if (selected) null else BorderStroke(PjmStroke.Regular, controlOutline)
    Box(
        modifier =
            modifier
                .clip(AppShapes.item)
                .background(bg)
                .then(if (border != null) Modifier.border(border, AppShapes.item) else Modifier)
                .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Tight, vertical = PjmSpacing.Compact),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = fg,
            )
            Spacer(Modifier.height(PjmSpacing.Hairline))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = subFg,
            )
        }
        if (selected) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(PjmSpacing.Micro)
                        .size(DayBadgeSize)
                        .clip(CircleShape)
                        .background(scheme.onPrimary.copy(alpha = 0.25f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Lucide.Check,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(DayCheckSize),
                )
            }
        }
    }
}

private val DayBadgeSize = 16.dp
private val DayCheckSize = 11.dp

private fun compactBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    return when {
        b >= 1024L * 1024 * 1024 -> ((b / (1024.0 * 1024 * 1024) * 10).toInt() / 10.0).toString() + "G"
        b >= 1024L * 1024 -> (b / (1024 * 1024)).toString() + "M"
        b >= 1024L -> (b / 1024).toString() + "K"
        else -> b.toString() + "B"
    }
}
