package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.transfer.PushScopePolicy
import com.dhhxfggg.pjm.domain.transfer.TransferSpaceGuard
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PagerArrowButton
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmLinearProgress
import com.dhhxfggg.pjm.ui.component.PjmSegmented
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.TransferUiState
import com.dhhxfggg.pjm.ui.viewmodel.TransferViewModel

internal fun pushCategoryLabelRes(category: String): Int =
    when (category) {
        "images" -> R.string.cat_short_images
        "videos" -> R.string.cat_short_videos
        "bili_videos" -> R.string.cat_short_bili_videos
        "audios" -> R.string.cat_short_audios
        "texts" -> R.string.cat_short_texts
        "pjm" -> R.string.cat_short_pjm
        else -> R.string.cat_short_others
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransferPushSection(
    state: TransferUiState,
    viewModel: TransferViewModel,
) {
    val task = state.push ?: state.task
    var showFailedDialog by remember { mutableStateOf(false) }
    var showPushConfirm by remember { mutableStateOf(false) }
    val summary = state.pushSummary

    SettingsCategory(title = stringResource(R.string.transfer_dir_push)) {
        // 1. 发送分类（多选胶囊，与取回分类命名一致；默认全选）
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.transfer_push_cat_title) + " · " + state.selectedPushCategories.size + "/" + PushScopePolicy.ALL_CATEGORIES.size,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextActionButton(
                text = stringResource(R.string.transfer_push_select_all_cats),
                onClick = { viewModel.selectAllPushCategories() },
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
            horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
            verticalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
            maxItemsInEachRow = 4,
        ) {
            PushScopePolicy.ALL_CATEGORIES.forEach { cat ->
                PjmChip(
                    selected = cat in state.selectedPushCategories,
                    onClick = { viewModel.togglePushCategory(cat) },
                    label = stringResource(pushCategoryLabelRes(cat)),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (state.selectedPushCategories.isEmpty()) {
            PushHintText(stringResource(R.string.transfer_push_need_cats_hint))
        }

        // 2. 显式「全部日期 / 按日期选」：不再用空集合暗含全部，杜绝误把全库发出去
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
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.transfer_push_summary_all_days) + " · " + stringResource(R.string.transfer_push_days_with_records, state.dates.size),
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

        // 3. 选择规模摘要 + 手机安全底线提示（一眼看清传什么、传多少）
        if (summary != null) {
            val catsText =
                if (summary.categoryCount >= PushScopePolicy.ALL_CATEGORIES.size) {
                    stringResource(R.string.transfer_push_summary_all_cats, summary.categoryCount)
                } else {
                    stringResource(R.string.transfer_push_summary_some_cats, summary.categoryCount)
                }
            val datesText = if (summary.isAllDates) stringResource(R.string.transfer_push_summary_all_days) else stringResource(R.string.transfer_push_summary_days_fmt, summary.dateCount)
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Tight),
                shape = AppShapes.inner,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
            ) {
                Column(modifier = Modifier.padding(PjmSpacing.Compact)) {
                    Text(
                        stringResource(
                            R.string.transfer_push_summary_line,
                            catsText,
                            datesText,
                            summary.fileCount,
                            FileUtils.formatFileSize(summary.totalBytes),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(PjmSpacing.Hair))
                    val reserveText =
                        FileUtils.formatFileSize(
                            TransferSpaceGuard.reserveBytes(viewModel.storageTotalBytes()).coerceAtMost(viewModel.storageUsableBytes().coerceAtLeast(0L)),
                        )
                    Text(
                        stringResource(R.string.transfer_phone_space_line, FileUtils.formatFileSize(viewModel.storageUsableBytes()), reserveText) +
                            (if (state.pcOnline) " · " + stringResource(R.string.transfer_recv_location) + " " + FileUtils.formatFileSize(state.pcFree) else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 4. 进度卡片放在按钮上方：日期网格再高也不会把进度顶出屏幕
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

        // 5. 开始按钮（需明确确认弹窗后才真正发送）
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Tight),
            horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
        ) {
            val canStart = summary?.canStart == true && state.pcOnline && !state.checking && task?.active != true
            PrimaryActionButton(
                text = stringResource(if (task?.active == true) R.string.transfer_in_progress else R.string.transfer_start_push),
                enabled = canStart,
                modifier = Modifier.weight(1f),
                onClick = { showPushConfirm = true },
            )
            if (task?.active == true) {
                TonalActionButton(
                    text = stringResource(R.string.transfer_stop),
                    onClick = { viewModel.stopPush() },
                )
            }
        }
    }

    if (showPushConfirm && summary != null) {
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
    if (showFailedDialog) {
        PushFailedListDialog(items = state.pushFailedItems, onDismiss = { showFailedDialog = false })
    }
}

@Composable
private fun PushHintText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair),
    )
}

@OptIn(ExperimentalLayoutApi::class)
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
    val catLabelResList =
        remember(state.selectedPushCategories) {
            state.selectedPushCategories.sorted().map { pushCategoryLabelRes(it) }
        }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Tight)) {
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
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.transfer_selected_days, state.selectedDates.size),
                style = MaterialTheme.typography.labelSmall,
                color = if (state.selectedDates.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextActionButton(
                text = stringResource(if (monthAllSelected) R.string.transfer_month_clear else R.string.transfer_month_select),
                onClick = { viewModel.toggleDates(monthDays) },
            )
        }
        monthDays.chunked(3).forEach { rowDays ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Tight)) {
                rowDays.forEach { day ->
                    val selected = day in state.selectedDates
                    val detail = viewModel.daySummaryForCategories(day, state.selectedPushCategories)
                    Surface(
                        modifier =
                            Modifier
                                .weight(1f)
                                .padding(vertical = PjmSpacing.Hair)
                                .clip(AppShapes.chip)
                                .clickable { viewModel.toggleDate(day) },
                        shape = AppShapes.chip,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Hair, vertical = PjmSpacing.Compact),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                day.substring(5),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                detail.first.toString() + " · " + compactBytes(detail.second),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.88f) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                repeat(3 - rowDays.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (state.selectedDates.isEmpty()) {
            PushHintText(stringResource(R.string.transfer_push_need_dates_hint))
        }
    }
}

private fun compactBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    return when {
        b >= 1024L * 1024 * 1024 -> ((b / (1024.0 * 1024 * 1024) * 10).toInt() / 10.0).toString() + "G"
        b >= 1024L * 1024 -> (b / (1024 * 1024)).toString() + "M"
        b >= 1024L -> (b / 1024).toString() + "K"
        else -> b.toString() + "B"
    }
}

@Composable
private fun PushProgressCard(
    state: TransferUiState,
    active: Boolean,
    done: Int,
    total: Int,
    bytes: Long,
    speed: Long,
    avgSpeed: Long,
    skipped: Int,
    failed: Int,
    error: String?,
    onShowFailed: () -> Unit,
) {
    val percent = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    val remaining = (total - done).coerceAtLeast(0)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Tight),
        shape = AppShapes.inner,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Column(modifier = Modifier.padding(PjmSpacing.Roomy)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (active) R.string.transfer_status_active else R.string.transfer_status_last),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text((percent * 100).toInt().toString() + "%", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(PjmSpacing.Tight))
            PjmLinearProgress(progress = percent, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(PjmSpacing.Tight))
            Text(
                stringResource(R.string.transfer_progress, done, total) +
                    " · " + FileUtils.formatFileSize(bytes) +
                    " · " + FileUtils.formatFileSize(speed) + "/s" +
                    (if (avgSpeed > 0) stringResource(R.string.transfer_avg_speed, FileUtils.formatFileSize(avgSpeed)) else "") +
                    (if (active) stringResource(R.string.transfer_remaining, remaining) else ""),
                style = MaterialTheme.typography.bodySmall,
            )
            if (skipped > 0 || failed > 0) {
                Text(
                    stringResource(R.string.transfer_skipped, skipped, failed) + (if (state.pushFailedItems.isNotEmpty()) "  ›" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = if (state.pushFailedItems.isNotEmpty()) Modifier.clickable(onClick = onShowFailed) else Modifier,
                )
            }
            error?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}
