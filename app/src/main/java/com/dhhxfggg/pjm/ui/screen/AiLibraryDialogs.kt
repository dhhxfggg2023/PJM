package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton

/**
 * 记忆 / 知识库批量删除的二次确认。
 *
 * 不在弹窗里再列一遍所有选中项：用户刚在列表里勾完，几百条全铺出来
 * 既滚不动也看不清。这里只报数量，把「选了几条」和「删什么」留给人脑确认；
 * 真正不可逆的点是确认按钮的实心红，而不是列表本身。
 */
@Composable
internal fun LibraryDeleteConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmButton = {
            DangerConfirmButton(text = confirmText, onClick = onConfirm)
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
