@file:Suppress("DEPRECATION")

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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    // 独立 Text 只负责视觉标签，不会自动成为输入框的无障碍名称；
    // 同一份 string 既给标签又给输入框的 contentDescription，读屏才能读出「这是什么框」。
    val hostLabel = stringResource(R.string.sandbox_credential_host_label)
    val secretLabel = stringResource(R.string.sandbox_credential_secret_label)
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
                text = hostLabel,
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            PjmTextField(
                value = host,
                onValueChange = { host = it },
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = hostLabel },
            )
            Spacer(Modifier.height(PjmSpacing.Normal))
            Text(
                text = secretLabel,
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            PjmTextField(
                value = secret,
                onValueChange = { secret = it },
                singleLine = true,
                // 明文不该停在屏幕上：旁边可能有人，也可能被截图
                visualTransformation = PasswordVisualTransformation(),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = secretLabel },
            )
        }
    }
}
