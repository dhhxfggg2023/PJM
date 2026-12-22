package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 插件账号池列表：每个账号一行，显示标签与当前标记；非当前账号点击即切换，右侧可移除。
 *
 * 单独成文件，避免把 [PluginAccountSection] 与基线大文件 [ProviderDetailPage] 继续撑大。
 */
@Composable
internal fun PluginAccountList(
    accounts: List<PjmPluginWireCodec.PluginAccount>,
    activeId: String?,
    onSelectAccount: (String) -> Unit,
    onRemoveAccount: (String) -> Unit,
) {
    if (accounts.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    // 移除账号不可撤销（插件会清掉该账号的登录凭据），先弹确认框再执行。
    var pendingRemove by remember { mutableStateOf<PjmPluginWireCodec.PluginAccount?>(null) }
    Spacer(Modifier.height(PjmSpacing.Normal))
    Text(
        text = stringResource(R.string.ai_plugin_accounts_title),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = scheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(PjmSpacing.Hair))
    Text(
        text = stringResource(R.string.ai_plugin_accounts_hint),
        style = MaterialTheme.typography.labelSmall,
        color = scheme.onSurfaceVariant,
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        accounts.forEach { account ->
            val isActive = account.active || account.id == activeId
            val rowModifier =
                if (isActive) {
                    Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Hair)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .clickable { onSelectAccount(account.id) }
                        .padding(vertical = PjmSpacing.Hair)
                }
            Row(modifier = rowModifier, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = account.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isActive) scheme.primary else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isActive) {
                    Spacer(Modifier.width(PjmSpacing.Hair))
                    Text(
                        text = stringResource(R.string.ai_plugin_account_current),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary,
                    )
                }
                TextActionButton(
                    text = stringResource(R.string.ai_plugin_account_remove),
                    onClick = { pendingRemove = account },
                )
            }
        }
    }
    pendingRemove?.let { account ->
        PjmAeroDialog(
            onDismissRequest = { pendingRemove = null },
            title = stringResource(R.string.ai_plugin_account_remove_title),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.ai_plugin_account_remove_confirm),
                    onClick = {
                        pendingRemove = null
                        onRemoveAccount(account.id)
                    },
                )
            },
            dismissButton = {
                TextActionButton(text = stringResource(R.string.ai_cancel), onClick = { pendingRemove = null })
            },
        ) {
            Text(
                text = stringResource(R.string.ai_plugin_account_remove_desc, account.label),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
