package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.UiText
import com.dhhxfggg.pjm.domain.util.UpdateChecker
import com.dhhxfggg.pjm.domain.util.UpdateController
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmLinearProgress
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke

// 检查更新、应用内下载与安装引导三个对话框。
//
// 「检查中 → 结果」共用同一个弹窗：拆成两个窗口会先关再开，视觉上闪两次。
// 下载状态由进程级的控制器持有，所以离开设置页或旋转屏幕都不会丢进度。
// 这三个弹窗只读状态、只发回调，不持有任何自己的 remember ——
// 对话框被销毁重建时不能影响更新流程本身。

/**
 * 检查更新：一个弹窗贯穿「检查中 → 结果」两个阶段。
 *
 * @param onDismissRequest 点遮罩或返回键。检查未结束时只关窗口、不清结果，
 *   避免把马上要回来的结果提前丢掉。
 * @param onDownload 用户点了「下载并安装」，由调用方交给进程级下载器
 * @param onClose 「知道了」/「取消」：关窗口并清掉本次结果
 */
@Composable
internal fun UpdateCheckDialog(
    checking: Boolean,
    result: UpdateChecker.CheckResult?,
    onDismissRequest: () -> Unit,
    onDownload: (UpdateChecker.CheckResult.UpdateAvailable) -> Unit,
    onClose: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismissRequest,
        title =
            when {
                checking -> stringResource(R.string.dialog_title_check_update)
                result is UpdateChecker.CheckResult.UpdateAvailable -> stringResource(R.string.dialog_title_update_available)
                result is UpdateChecker.CheckResult.UpToDate -> stringResource(R.string.dialog_title_update_uptodate)
                else -> stringResource(R.string.dialog_title_update_failed)
            },
        icon =
            if (checking) {
                { PjmCircularProgress(size = 24.dp, strokeWidth = PjmStroke.Emphasis) }
            } else {
                null
            },
        confirmButton = {
            when (result) {
                null -> Unit
                is UpdateChecker.CheckResult.UpdateAvailable ->
                    // 「下载并安装」是这个弹窗唯一的前进动作
                    PrimaryActionButton(
                        text = stringResource(R.string.action_download_install),
                        onClick = { onDownload(result) },
                    )

                else ->
                    // 已是最新 / 检查失败：这里只有「知道了」这一个出口
                    TextActionButton(
                        text = stringResource(R.string.action_dismiss),
                        onClick = onClose,
                    )
            }
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.action_cancel), onClick = onClose)
        },
    ) {
        when {
            checking ->
                Text(stringResource(R.string.dialog_msg_checking_update), style = MaterialTheme.typography.bodyMedium)
            result is UpdateChecker.CheckResult.UpdateAvailable -> {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.label_update_current, result.currentVersion),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(R.string.label_update_latest, result.latestVersion),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    // 与横幅弹窗一致：体积来自 Release asset，读不到就不写
                    result.apkSizeBytes?.let { bytes ->
                        val size = FileUtils.formatFileSize(bytes)
                        Text(
                            stringResource(R.string.msg_update_package_size, size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(PjmSpacing.Small))
                    Text(
                        stringResource(R.string.msg_update_inapp_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (result.releaseNotes.isNotBlank()) {
                        Spacer(Modifier.height(PjmSpacing.Normal))
                        Text(
                            stringResource(R.string.label_update_release_notes),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(PjmSpacing.Hair))
                        Text(
                            result.releaseNotes,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            result is UpdateChecker.CheckResult.UpToDate ->
                Text(stringResource(R.string.msg_update_uptodate, result.currentVersion), style = MaterialTheme.typography.bodyMedium)
            result is UpdateChecker.CheckResult.Failed ->
                Text(result.message.asString(), style = MaterialTheme.typography.bodyMedium)
            else -> Unit
        }
    }
}

/**
 * 应用内下载进度。
 *
 * 下载由进程级控制器推进，离开页面不会中断；但用户可以在这里取消，
 * 已下载部分与断点元数据保留，下次点下载可以继续。
 */
@Composable
internal fun UpdateDownloadProgressDialog(progress: Float) {
    PjmAeroDialog(
        onDismissRequest = { },
        title = stringResource(R.string.dialog_title_downloading),
        confirmButton = {},
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.action_cancel_download),
                onClick = { UpdateController.cancelDownload() },
            )
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            PjmLinearProgress(progress = progress, modifier = Modifier.fillMaxWidth(), height = 6.dp)
            Spacer(Modifier.height(PjmSpacing.Normal))
            Text(
                "${(progress * 100).toInt()}%",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(PjmSpacing.Hair))
            Text(
                stringResource(R.string.msg_downloading_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 下载失败或安装被拦时的引导。
 *
 * 主操作是「去浏览器下载」：这条链路已经走到失败，应用内重试大概率同样失败，
 * 给一个能真正走通的手动出口比让用户反复点重试有用。
 */
@Composable
internal fun UpdateDownloadFailedDialog(message: UiText) {
    val context = LocalContext.current
    val text = message.asString()
    PjmAeroDialog(
        onDismissRequest = { UpdateController.consumeMessage() },
        title = stringResource(R.string.dialog_title_download_failed),
        confirmButton = {
            // 兜底出口：打开浏览器手动下载是这条失败链路里唯一的前进动作
            PrimaryActionButton(
                text = stringResource(R.string.action_browser_download),
                onClick = {
                    UpdateController.consumeMessage()
                    UpdateChecker.openReleasePage(context)
                },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.action_cancel), onClick = { UpdateController.consumeMessage() })
        },
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
