package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.BackupReminderViewModel

/**
 * 首页增量备份提醒条（功能 6）。
 *
 * 纯本地判断超阈值才出现，不发系统通知；三个动作分别是
 * 「立即备份」（跳全量备份页）、「稍后提醒 7 天」「不再提醒（设置中可重开）」。
 */
@Composable
fun BackupReminderBanner(
    onGoToBackup: () -> Unit,
    viewModel: BackupReminderViewModel = hiltViewModel(),
) {
    val visible by viewModel.showReminder.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refresh() }
    if (!visible) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact)) {
            Text(
                text = stringResource(R.string.backup_reminder_text),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CompactActionButton(text = stringResource(R.string.backup_reminder_now), onClick = onGoToBackup)
                Spacer(Modifier.width(PjmSpacing.Tight))
                TextActionButton(text = stringResource(R.string.backup_reminder_later), onClick = viewModel::snooze)
                Spacer(Modifier.width(PjmSpacing.Tight))
                TextActionButton(text = stringResource(R.string.backup_reminder_disable), onClick = viewModel::disable)
            }
        }
    }
}
