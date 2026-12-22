package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCredentialDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.screen.aiproviders.GeneralPluginsSection
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue

/**
 * 插件列表。
 *
 * ### 为什么把权限摊开写在每一条上
 * 用户判断「要不要留着一个插件」的唯一依据，就是它到底能碰什么。
 * 把这些藏进详情页，等于让人凭名字猜 —— 而名字是插件自己起的。
 * 所以「可访问」「可使用凭据」直接列在卡片上，空的时候明说「不访问网络」。
 */
@Composable
internal fun PluginsSettings(onOpenProviderProfile: (String) -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { SandboxPluginStore(context) }
    val credentials = remember { SandboxCredentialStore(context) }
    var plugins by remember { mutableStateOf(store.installed()) }
    var pendingUninstall by remember { mutableStateOf<SandboxPlugin?>(null) }
    var credentialHost by remember { mutableStateOf<String?>(null) }
    // 资源字符串在组合作用域取，别在回调里用 context.getString：
    // 后者不感知 Configuration 变化，切语言/字号后会拿到过期文案。
    val savedMessage = stringResource(R.string.sandbox_credential_saved)
    val failedMessage = stringResource(R.string.sandbox_credential_failed)

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // 插件包（.pjmplugin）：导入 / 启停 / 卸载；声明了模型服务能力的可进入模型服务。
        GeneralPluginsSection(onOpenProviderProfile = onOpenProviderProfile)
        if (plugins.isEmpty()) {
            SettingsCategory(title = stringResource(R.string.settings_title_plugins)) {
                Column(modifier = Modifier.padding(PjmSpacing.Large)) {
                    Text(
                        text = stringResource(R.string.sandbox_plugins_empty),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(Modifier.height(PjmSpacing.Small))
                    Text(
                        text = stringResource(R.string.sandbox_plugins_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            plugins.forEach { plugin ->
                SettingsCategory(title = plugin.name) {
                    Column(modifier = Modifier.padding(PjmSpacing.Large)) {
                        Text(
                            text = plugin.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(PjmSpacing.Small))
                        PermissionLine(
                            label = stringResource(R.string.sandbox_plugin_hosts),
                            values = plugin.allowHosts,
                        )
                        if (plugin.credentialHosts.isNotEmpty()) {
                            Spacer(Modifier.height(PjmSpacing.Hair))
                            PermissionLine(
                                label = stringResource(R.string.sandbox_plugin_credential_hosts),
                                values = plugin.credentialHosts,
                            )
                            // 每个声明了凭据的主机给一个录入入口：
                            // 没有它，插件能带凭据发请求却永远没有凭据可用。
                            plugin.credentialHosts.forEach { host ->
                                val configured = credentials.hasCredential(host)
                                TextActionButton(
                                    text =
                                        if (configured) {
                                            stringResource(R.string.sandbox_credential_configured) + " · " + host
                                        } else {
                                            stringResource(R.string.sandbox_credential_title) + " · " + host
                                        },
                                    onClick = { credentialHost = host },
                                )
                            }
                        }
                        Spacer(Modifier.height(PjmSpacing.Small))
                        TextActionButton(
                            text = stringResource(R.string.sandbox_plugin_uninstall),
                            onClick = { pendingUninstall = plugin },
                        )
                    }
                }
            }
        }
        SettingsBottomSpacer()
    }

    pendingUninstall?.let { plugin ->
        PjmAeroDialog(
            onDismissRequest = { pendingUninstall = null },
            title = stringResource(R.string.sandbox_plugin_uninstall),
            confirmButton = {
                TextActionButton(
                    text = stringResource(R.string.sandbox_plugin_uninstall),
                    onClick = {
                        store.uninstall(plugin.id)
                        plugins = store.installed()
                        pendingUninstall = null
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { pendingUninstall = null },
                )
            },
        ) {
            Text(stringResource(R.string.sandbox_plugin_uninstall_confirm, plugin.name))
        }
    }

    credentialHost?.let { host ->
        PjmCredentialDialog(
            initialHost = host,
            onDismiss = { credentialHost = null },
            onConfirm = { target, secret ->
                val saved = credentials.save(target, secret)
                // 保存失败必须说清楚：用户会以为填好了，下次却还是没有凭据
                com.dhhxfggg.pjm.domain.util.AppNoticeBus.warning(
                    title = if (saved) savedMessage else failedMessage,
                )
                credentialHost = null
                plugins = store.installed()
            },
        )
    }
}

/** 一行权限摘要：标签 + 逗号分隔的值；值为空时显示「不访问网络」 */
@Composable
private fun PermissionLine(
    label: String,
    values: List<String>,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label + "：",
            style = MaterialTheme.typography.labelMedium,
            color = PresetDustyBlue,
        )
        Spacer(Modifier.width(PjmSpacing.Hair))
        Text(
            text =
                if (values.isEmpty()) {
                    stringResource(R.string.sandbox_plugin_no_hosts)
                } else {
                    values.joinToString("、")
                },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
