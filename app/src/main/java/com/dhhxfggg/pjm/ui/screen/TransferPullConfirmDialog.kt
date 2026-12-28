package com.dhhxfggg.pjm.ui.screen

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.transfer.PcFolder
import com.dhhxfggg.pjm.domain.transfer.PullConfirmationPolicy
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton

/**
 * 「从电脑取回」前的确认弹窗。
 *
 * 旧行为：点「导入到手机」直接开始拉取并写入资源柜，用户看不到选了多大一批、也没有误触撤销。
 * 现在先展示已选文件夹/文件数与总体积，确认才导入；取消只关闭，不产生任何写入。
 * 未选中任何仍存在的文件夹时不渲染（返回空）。
 */
@Composable
internal fun TransferPullConfirmDialog(
    folders: List<PcFolder>,
    selectedKeys: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val summary = remember(folders, selectedKeys) { PullConfirmationPolicy.summarize(folders, selectedKeys) } ?: return
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.transfer_pull_confirm_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.transfer_pull_confirm_action),
                onClick = onConfirm,
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Text(
            stringResource(
                R.string.transfer_pull_confirm_msg,
                summary.folderCount,
                summary.fileCount,
                FileUtils.formatFileSize(summary.totalBytes),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
