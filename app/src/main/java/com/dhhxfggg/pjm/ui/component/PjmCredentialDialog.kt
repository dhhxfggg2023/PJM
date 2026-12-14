package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 插件凭据录入弹窗。
 *
 * ### 为什么是弹窗而不是设置项
 * 凭据只在「第一次需要它」的时候问，且问完就再也看不到明文：
 * 存进 AndroidKeyStore，之后设置页只显示「已配置」。
 * 把它做成设置项会诱导用户反复查看/编辑，而这里的设计意图恰恰是「填一次就别管」。
 *
 * ### 主机名可编辑
 * 预填的是插件声明的主机，但允许改 —— 用户可能想给另一个域配置。
 * 真正决定凭据发给谁的是这里填的主机，不是插件说了算。
 */
@Composable
fun PjmCredentialDialog(
    initialHost: String,
    onDismiss: () -> Unit,
    onConfirm: (host: String, secret: String) -> Unit,
) {
    var host by remember(initialHost) { mutableStateOf(initialHost) }
    var secret by remember { mutableStateOf("") }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.sandbox_credential_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_save),
                enabled = host.isNotBlank() && secret.isNotBlank(),
                onClick = { onConfirm(host.trim(), secret) },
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
                text = stringResource(R.string.sandbox_credential_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Normal))
            Text(
                text = stringResource(R.string.sandbox_credential_host_label),
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            PjmTextField(
                value = host,
                onValueChange = { host = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(PjmSpacing.Normal))
            Text(
                text = stringResource(R.string.sandbox_credential_secret_label),
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            PjmTextField(
                value = secret,
                onValueChange = { secret = it },
                singleLine = true,
                // 明文不该停在屏幕上：旁边可能有人，也可能被截图
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
