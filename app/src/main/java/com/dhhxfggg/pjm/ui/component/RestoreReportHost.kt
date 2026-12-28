package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.backup.RestoreReport
import com.dhhxfggg.pjm.domain.backup.RestoreReportStore
import com.dhhxfggg.pjm.domain.backup.restoreFailureReasonResId
import com.dhhxfggg.pjm.domain.backup.rollbackStepResId
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 冷启动后消费一次全量恢复结论：展示成功摘要或失败原因与回滚汇总，确认后清除持久化报告。 */
@Composable
internal fun RestoreReportHost() {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var report by remember { mutableStateOf<RestoreReport?>(null) }
    LaunchedEffect(Unit) {
        val pending = withContext(Dispatchers.IO) { RestoreReportStore.peekPending(context = context) }
        report = pending
    }
    val current = report ?: return
    RestoreReportDialog(report = current, onDismiss = {
        report = null
        scope.launch {
            withContext(Dispatchers.IO) { RestoreReportStore.clearPending(context = context) }
        }
    })
}

/** 无状态恢复结论弹窗：便于组合测试直接驱动成功/回滚成功/回滚失败三态。 */
@Composable
internal fun RestoreReportDialog(
    report: RestoreReport,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title =
            stringResource(
                if (report.success) R.string.pjm_restore_report_success_title else R.string.pjm_restore_report_failed_title,
            ),
        confirmButton = {
            PrimaryActionButton(text = stringResource(R.string.pjm_restore_report_dismiss), onClick = onDismiss)
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (report.success) {
                Text(
                    text =
                        stringResource(
                            R.string.pjm_restore_report_success_detail,
                            report.restoredCounts["memoryHot"] ?: 0,
                            report.restoredCounts["memoryArchive"] ?: 0,
                            report.restoredCounts["knowledge"] ?: 0,
                            report.restoredCounts["providers"] ?: 0,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                report.failureReason?.let {
                    Text(text = stringResource(restoreFailureReasonResId(it)), style = MaterialTheme.typography.bodyMedium)
                }
                if (report.rollbackAttempted && report.rollbackFailedSteps.isEmpty()) {
                    Text(
                        text = stringResource(R.string.pjm_restore_report_rolled_back),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = PjmSpacing.Small),
                    )
                }
                if (report.rollbackFailedSteps.isNotEmpty()) {
                    val labels = StringBuilder()
                    report.rollbackFailedSteps.forEachIndexed { index, step ->
                        if (index > 0) labels.append('、')
                        val resId = rollbackStepResId(step)
                        labels.append(if (resId != null) stringResource(resId) else step)
                    }
                    Text(
                        text = stringResource(R.string.pjm_restore_report_rollback_failed, labels),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = PjmSpacing.Small),
                    )
                }
                if (report.rollbackBackupRetained) {
                    Text(
                        text = stringResource(R.string.pjm_restore_report_rollback_retained),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = PjmSpacing.Small),
                    )
                }
            }
        }
    }
}
