package com.dhhxfggg.pjm.ui.screen

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.MonitorSmartphone
import com.composables.icons.lucide.ShieldAlert
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.transfer.PcFolder
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PagerArrowButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCheckbox
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmLinearProgress
import com.dhhxfggg.pjm.ui.component.PjmSegmented
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.viewmodel.TransferUiState
import com.dhhxfggg.pjm.ui.viewmodel.TransferViewModel

@Composable
internal fun TransferSettings(transferViewModel: TransferViewModel = hiltViewModel()) {
    val state by transferViewModel.state.collectAsStateWithLifecycle()
    var mode by remember { mutableIntStateOf(0) } // 0 = 发到电脑，1 = 从电脑取回
    // Android 10 及以下开启传输服务前的风险确认（令牌文件在共享存储里，见 #153）
    var showLegacyTokenWarning by remember { mutableStateOf(false) }
    // 取回前的二次确认：旧行为点一下「导入到手机」就直接拉取写入资源柜，看不到选中规模也容易误触
    var showPullConfirm by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = PjmSpacing.ScreenGutter),
        ) {
            SettingsCategory(title = stringResource(R.string.transfer_group_usb)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.transfer_pc_tool),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(PjmSpacing.Small))
                    Box(
                        modifier =
                            Modifier
                                .size(PjmSpacing.Tight)
                                .background(
                                    if (state.pcOnline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    AppShapes.pill,
                                ),
                    )
                    Spacer(Modifier.width(PjmSpacing.Micro))
                    Text(
                        stringResource(if (state.pcOnline) R.string.transfer_online else R.string.transfer_offline),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.pcOnline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    TextActionButton(
                        text = stringResource(if (state.checking) R.string.transfer_testing else R.string.transfer_test_connection),
                        enabled = !state.checking,
                        onClick = { transferViewModel.probe() },
                    )
                }
                if (state.pcOnline) {
                    StatusLine(stringResource(R.string.transfer_recv_location), state.pcRoot, true)
                    StatusLine(
                        stringResource(R.string.transfer_disk),
                        stringResource(
                            R.string.transfer_disk_free,
                            state.pcFs,
                            FileUtils.formatFileSize(state.pcFree),
                            FileUtils.formatFileSize(state.pcTotal),
                        ),
                        true,
                    )
                }
                if (state.checking) {
                    PjmLinearProgress(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair))
                }
                SettingsSwitch(
                    icon = Lucide.MonitorSmartphone,
                    title = stringResource(R.string.transfer_start_service),
                    description = stringResource(R.string.transfer_start_service_desc),
                    checked = state.serverRunning,
                    onCheckedChange = { enabled ->
                        // Android 10 及以下令牌写共享存储，其它应用也能读取并连回环服务拖走资源柜（#153），因此先显式告知再开
                        if (enabled && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                            showLegacyTokenWarning = true
                        } else {
                            transferViewModel.toggleServer()
                        }
                    },
                )
            }

            if (!state.serverRunning) {
                SettingsCategory(title = stringResource(R.string.transfer_howto)) {
                    Hint(stringResource(R.string.transfer_step1))
                    Hint(stringResource(R.string.transfer_step2))
                    Hint(stringResource(R.string.transfer_step3))
                    Hint(stringResource(R.string.transfer_step4))
                }
            } else {
                // 方向切换用分段控件（互斥单选），不再单独开一张「方向」卡叠两个胶囊
                PjmSegmented(
                    options = listOf(stringResource(R.string.transfer_dir_push), stringResource(R.string.transfer_dir_pull)),
                    selectedIndex = mode,
                    onSelect = { mode = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
                )
                if (mode == 0) {
                    TransferPushSection(
                        state = state,
                        viewModel = transferViewModel,
                        showFooter = false,
                    )
                } else {
                    ImportSection(
                        state = state,
                        onToggle = transferViewModel::toggleFolder,
                        onToggleMany = transferViewModel::toggleFolders,
                        onStop = transferViewModel::stopImport,
                    )
                }
            }

            // 结果就地显示在对应按钮下方：只在页面底部给一行小字，点了按钮会看不到任何反馈
            state.message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
                )
            }

            // 末尾补出底栏与固定操作条高度，保证最后一条内容也能完整滚出来
            SettingsBottomSpacer()
            Spacer(Modifier.height(StickyActionReserve))
        }
        if (state.serverRunning) {
            Surface(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = PjmSpacing.ScreenGutter)
                        .padding(bottom = StickyActionBottomPadding),
                shape = AppShapes.panel,
                shadowElevation = PjmSpacing.Hair,
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(PjmStroke.Hairline, MaterialTheme.colorScheme.outlineVariant),
            ) {
                if (mode == 0) {
                    TransferPushActionBar(
                        state = state,
                        viewModel = transferViewModel,
                        modifier = Modifier.padding(PjmSpacing.Hair),
                    )
                } else {
                    Column(modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact)) {
                        Text(
                            stringResource(R.string.transfer_selected_folders, state.selected.size),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.selected.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = PjmSpacing.Tight),
                            horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PrimaryActionButton(
                                text = stringResource(if (state.importing) R.string.transfer_importing else R.string.transfer_import_to_phone),
                                enabled = !state.importing && state.selected.isNotEmpty() && state.pcOnline,
                                modifier = Modifier.weight(1f),
                                onClick = { showPullConfirm = true },
                            )
                            if (state.importing) {
                                TonalActionButton(text = stringResource(R.string.transfer_stop), onClick = transferViewModel::stopImport)
                            }
                        }
                    }
                }
            }
        }
    }
    if (showLegacyTokenWarning) {
        PjmAeroDialog(
            onDismissRequest = { showLegacyTokenWarning = false },
            title = stringResource(R.string.transfer_legacy_token_title),
            icon = { Icon(Lucide.ShieldAlert, null, tint = MaterialTheme.colorScheme.error) },
            confirmButton = {
                // 走统一五级「危险确认」档（实心红），不另造按钮层级
                DangerConfirmButton(
                    text = stringResource(R.string.action_continue_anyway),
                    onClick = {
                        showLegacyTokenWarning = false
                        transferViewModel.toggleServer()
                    },
                )
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showLegacyTokenWarning = false }) },
        ) {
            Text(stringResource(R.string.transfer_legacy_token_msg), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (showPullConfirm) {
        TransferPullConfirmDialog(
            folders = state.folders,
            selectedKeys = state.selected,
            onDismiss = { showPullConfirm = false },
            onConfirm = {
                showPullConfirm = false
                transferViewModel.importSelected()
            },
        )
    }
}

@Composable
private fun StatusLine(
    label: String,
    value: String,
    good: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(84.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            maxLines = 2,
        )
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportSection(
    state: TransferUiState,
    onToggle: (String) -> Unit,
    onToggleMany: (List<String>) -> Unit,
    onStop: () -> Unit,
) {
    SettingsCategory(title = stringResource(R.string.transfer_dir_pull)) {
        if (state.folders.isEmpty()) {
            Hint(
                stringResource(
                    if (state.pcOnline) R.string.transfer_pc_empty else R.string.transfer_pc_offline,
                ),
            )
        } else {
            // 电脑端按「分类×日期」建目录，先选分类再按月翻页；勾选状态跨页保留（state.selected 是全集）
            val categories =
                remember(state.folders) {
                    state.folders
                        .map { it.category }
                        .distinct()
                        .sortedBy(::categoryRank)
                }
            var picked by remember(categories) { mutableStateOf(categories.firstOrNull().orEmpty()) }
            val category = categories.firstOrNull { it == picked } ?: categories.firstOrNull().orEmpty()
            val categoryFolders =
                remember(state.folders, category) {
                    state.folders.filter { it.category == category }
                }
            val months =
                remember(categoryFolders) {
                    categoryFolders
                        .map { it.date.take(7) }
                        .distinct()
                        .sortedDescending()
                }
            var monthIdx by remember(months) { mutableIntStateOf(0) }
            val safeIdx = monthIdx.coerceIn(0, (months.size - 1).coerceAtLeast(0))
            val month = months.getOrNull(safeIdx)
            val monthFolders =
                remember(categoryFolders, month) {
                    if (month == null) emptyList() else categoryFolders.filter { it.date.startsWith(month) }
                }
            val monthSelected = monthFolders.isNotEmpty() && monthFolders.all { it.key in state.selected }

            // 分类胶囊按每行 4 个显式等宽排布，与发送页完全一致
            categories.chunked(4).forEach { rowCats ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro),
                    horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
                ) {
                    rowCats.forEach { c ->
                        PjmChip(
                            selected = c == category,
                            onClick = { picked = c },
                            label = stringResource(categoryLabelRes(c)),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(4 - rowCats.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Text(
                stringResource(R.string.transfer_folder_count, state.folders.size) +
                    " · " + stringResource(R.string.transfer_selected_folders, state.selected.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal),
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
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.transfer_month_days, monthFolders.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(
                    text =
                        stringResource(
                            if (monthSelected) R.string.transfer_month_clear else R.string.transfer_month_select,
                        ),
                    onClick = { onToggleMany(monthFolders.map { it.key }) },
                )
            }
            monthFolders.forEach { folder ->
                FolderRow(folder, folder.key in state.selected) { onToggle(folder.key) }
            }
        }
        if (state.importing || state.importTotal > 0) {
            val percent = if (state.importTotal > 0) state.importDone.toFloat() / state.importTotal else 0f
            PjmLinearProgress(
                progress = percent,
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            Hint(
                stringResource(R.string.transfer_import_progress, state.importDone, state.importTotal) +
                    " · " + FileUtils.formatFileSize(state.importBytes) +
                    " · " + FileUtils.formatFileSize(state.importSpeed) + "/s" +
                    (if (state.importAvgSpeed > 0) stringResource(R.string.transfer_avg_speed, FileUtils.formatFileSize(state.importAvgSpeed)) else "") +
                    (state.importError?.let { " · " + it } ?: ""),
            )
        }
    }
}

@Composable
private fun FolderRow(
    folder: PcFolder,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(AppShapes.item)
            .clickable(onClick = onClick)
            .padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PjmCheckbox(checked = selected, onCheckedChange = null)
        Spacer(Modifier.width(PjmSpacing.Tight))
        Column(Modifier.weight(1f)) {
            // 分类与月份已在上面选好，行里只留「月-日」，省掉重复的分类名
            Text(
                if (folder.date.length >= 10) folder.date.substring(5) else folder.date,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                stringResource(
                    R.string.transfer_folder_meta_short,
                    folder.count,
                    FileUtils.formatFileSize(folder.size),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun categoryLabelRes(category: String): Int =
    when (category) {
        "images" -> R.string.cat_short_images
        "videos" -> R.string.cat_short_videos
        "bili_videos" -> R.string.cat_chip_bili
        "audios" -> R.string.cat_short_audios
        "texts" -> R.string.cat_short_texts
        "pjm" -> R.string.cat_short_pjm
        else -> R.string.cat_short_others
    }

/** 分类在「取回」列表里的顺序：与文件库一致，不随电脑端返回顺序变化 */
private fun categoryRank(category: String): Int =
    when (category) {
        "images" -> 0
        "videos" -> 1
        "bili_videos" -> 2
        "audios" -> 3
        "texts" -> 4
        "pjm" -> 5
        else -> 6
    }

/** 月份标题（yyyy-MM → 本地化的「YYYY年M月」/「YYYY-MM」） */
@Composable
internal fun monthTitle(month: String?): String =
    if (month == null) {
        ""
    } else {
        stringResource(
            R.string.transfer_month_label,
            month.substring(0, 4).toIntOrNull() ?: 0,
            month.substring(5, 7).toIntOrNull() ?: 0,
        )
    }

private val StickyActionReserve = PjmSpacing.FeatureRowHeight + PjmSpacing.FeatureRowHeight
private val StickyActionBottomPadding = com.dhhxfggg.pjm.ui.component.BottomNavBarVerticalPadding * 2 + com.dhhxfggg.pjm.ui.component.BottomNavBarContentHeight + com.dhhxfggg.pjm.ui.component.BottomNavBarTopFade + PjmSpacing.Small
