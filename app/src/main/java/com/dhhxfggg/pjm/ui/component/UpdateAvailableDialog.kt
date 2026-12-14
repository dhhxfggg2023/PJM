package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.UpdateChecker
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 点更新横幅之后弹出来的「有哪些新东西」。
 *
 * ### 为什么点横幅不再直接下载
 * 「发现新版本」和「我要装」是两件事。原来点一下横幅就静默下载并弹系统安装器，
 * 用户还没看到这一版改了什么就已经在装 —— 更新日志写在 Release 里却没人读。
 * 现在横幅只是**入口**：先看更新内容，再决定装还是跳过。
 *
 * ### 两个按钮的语义
 * - 左下「跳过此次更新」：只跳过**这一个版本**（按 tag 记住）。
 *   下一版发布时照常提示，不会变成「把以后所有更新都关掉」的开关。
 * - 右下「下载并安装」：真正开始下载，进度回到横幅上显示。
 *
 * @param update 待安装的更新（含 tag、当前版本与发布说明）
 * @param onSkip 跳过这一版
 * @param onDownload 下载并安装
 * @param onDismissRequest 点遮罩或返回键：只关窗口，不算跳过
 */
@Composable
fun UpdateAvailableDialog(
    update: UpdateChecker.CheckResult.UpdateAvailable,
    onSkip: () -> Unit,
    onDownload: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.dialog_title_update_available),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_download_install),
                onClick = onDownload,
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.action_skip_this_update),
                onClick = onSkip,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.label_update_version_pair, update.latestVersion, update.currentVersion),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            // 体积只在 Release 真给了 size 时显示（见 UpdateAvailable.apkSizeBytes）：
            // 写死一个「约 4~5 MB」过一版就是错的。
            update.apkSizeBytes?.let { bytes ->
                Text(
                    text = stringResource(R.string.msg_update_package_size, FileUtils.formatFileSize(bytes)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(PjmSpacing.Compact))
            Text(
                text = stringResource(R.string.label_update_release_notes),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(PjmSpacing.Hair))
            // 发布说明可以很长：限高 + 内部滚动，而不是把弹窗撑到屏幕外
            val notes =
                update.releaseNotes.ifBlank { stringResource(R.string.msg_update_no_release_notes) }
            Text(
                text = notes,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            Text(
                text = stringResource(R.string.msg_update_inapp_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Hair))
            // 说明「跳过」的范围：用户最担心的就是「点一次以后全没了」
            Text(
                text = stringResource(R.string.msg_update_skip_scope),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
        }
    }
}
