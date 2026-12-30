package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import com.composables.icons.lucide.File
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.transfer.PushScopePolicy
import com.dhhxfggg.pjm.domain.transfer.PushSelectionSummary
import com.dhhxfggg.pjm.domain.transfer.TransferDryRun
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.FileThumbnail
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.TransferFailedItem

@Composable
internal fun TransferPushConfirmDialog(
    summary: PushSelectionSummary,
    pcRoot: String,
    pcFree: Long,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val catsText =
        if (summary.categoryCount >= PushScopePolicy.ALL_CATEGORIES.size) {
            stringResource(R.string.transfer_push_summary_all_cats, summary.categoryCount)
        } else {
            stringResource(R.string.transfer_push_summary_some_cats, summary.categoryCount)
        }
    val datesText = if (summary.isAllDates) stringResource(R.string.transfer_push_summary_all_days) else stringResource(R.string.transfer_push_summary_days_fmt, summary.dateCount)
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.transfer_push_confirm_title),
        confirmButton = {
            PrimaryActionButton(text = stringResource(R.string.transfer_push_confirm_action), onClick = onConfirm)
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Text(
            stringResource(
                R.string.transfer_push_confirm_msg,
                pcRoot,
                catsText,
                datesText,
                summary.fileCount,
                FileUtils.formatFileSize(summary.totalBytes),
                FileUtils.formatFileSize(pcFree),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** 失败文件行：图片/视频显示缩略图，其余显示文件图标（从原 ExportSection 原样保留）。 */
@Composable
internal fun FailedFileRow(item: TransferFailedItem) {
    val entity = item.entity
    val hasThumb = entity != null && (entity.isImage || FileUtils.isVideoFile(entity.name))
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.item)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .padding(horizontal = PjmSpacing.Compact, vertical = PjmSpacing.Small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(48.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (entity != null && hasThumb) {
                FileThumbnail(fileEntity = entity, size = 160, crossfade = true, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Lucide.File, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(PjmSpacing.Normal))
            }
        }
        Spacer(Modifier.width(PjmSpacing.Compact))
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.reason.isNotBlank()) {
                Text(item.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun PushFailedListDialog(
    items: List<TransferFailedItem>,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.transfer_failed_list_title),
        confirmButton = { TextActionButton(text = stringResource(R.string.action_close), onClick = onDismiss) },
    ) {
        Column {
            Text(
                stringResource(R.string.transfer_failed_list_hint, items.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Small))
            LazyColumn(
                modifier = Modifier.heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
            ) {
                items(items, key = { it.entity?.relativePath ?: it.name }) { item -> FailedFileRow(item) }
            }
        }
    }
}

/**
 * 发送前差异预览（Dry-run，功能 5）。
 *
 * 「新增 X 个 / 已存在跳过 Y 个 / 预计字节 Z / 异常 W 个」；
 * 旧版 PJM-Link 无 /api/pc/diff 时 [summary.supported] 为 false，按钮文案降级为直接传输。
 */
@Composable
internal fun TransferDryRunDialog(
    summary: TransferDryRun.Summary?,
    onPreview: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.transfer_dryrun_title),
        confirmButton = {
            PrimaryActionButton(text = stringResource(R.string.transfer_dryrun_confirm), onClick = onConfirm)
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        if (summary == null) {
            Text(stringResource(R.string.transfer_dryrun_hint), style = MaterialTheme.typography.bodyMedium)
        } else if (!summary.supported) {
            Text(stringResource(R.string.transfer_dryrun_unsupported), style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(
                stringResource(
                    R.string.transfer_dryrun_result,
                    summary.newCount,
                    summary.skipCount,
                    FileUtils.formatFileSize(summary.wouldTransferBytes),
                    summary.problemCount,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (summary == null || !summary.supported) {
            Spacer(Modifier.height(PjmSpacing.Tight))
            TextActionButton(text = stringResource(R.string.transfer_dryrun_preview), onClick = onPreview)
        }
    }
}
