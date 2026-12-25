package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.EnhancedPasswordInput
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 库内压缩包解压密码弹窗（纯状态组件，不内嵌 `hiltViewModel`）。
 *
 * - 由页面级宿主把状态放在存活层级，触发按钮关闭后弹窗仍正常组合；
 * - 输入走 [EnhancedPasswordInput]：默认掩码（可切眼睛）、关闭输入法自动纠错；
 * - 标题用中性「加密归档」，密码错误时就地红字报错；取消按钮文案为「取消」。
 */
@Composable
internal fun ArchiveExtractPasswordDialog(
    archiveName: String,
    password: String,
    onPasswordChange: (String) -> Unit,
    wrongPassword: Boolean = false,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_encrypted_archive),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_confirm),
                onClick = { onConfirm(password) },
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text =
                    if (wrongPassword) {
                        stringResource(R.string.error_extract_password_wrong, archiveName)
                    } else {
                        stringResource(R.string.dialog_msg_password_required, archiveName)
                    },
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (wrongPassword) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(PjmSpacing.ScreenGutter))
            EnhancedPasswordInput(
                password = password,
                onPasswordChange = onPasswordChange,
            )
        }
    }
}
