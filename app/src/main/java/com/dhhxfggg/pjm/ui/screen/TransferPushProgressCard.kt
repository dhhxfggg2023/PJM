package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmLinearProgress
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.TransferUiState

@Composable
internal fun PushProgressCard(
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
