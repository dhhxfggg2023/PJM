package com.dhhxfggg.pjm.ui.screen.aiproviders

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.UiText
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.screen.SettingsBottomSpacer
import com.dhhxfggg.pjm.ui.screen.SettingsCategory
import com.dhhxfggg.pjm.ui.screen.SettingsSwitch
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.launch

/**
 * 插件包管理区（.pjmplugin）。
 *
 * 与下方 QuickJS 沙箱插件列表并列显示在设置 → AI 助手 → 插件页：
 * 沙箱插件是给 AI 用的工具脚本；这里的插件包是宿主加载的原生扩展，可以按自身声明提供
 * 模型服务或其他能力 —— 页面文案不预设它一定是聊天模型服务。
 * 导入入口只接受 `.pjmplugin`（本质是 zip），由宿主校验 manifest、主机白名单与 DEX。
 */
@Composable
internal fun GeneralPluginsSection(
    onOpenProviderProfile: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val manager = remember(context) { obtainManager(context) }
    val scope = rememberCoroutineScope()
    val iconPack = rememberIconPack()
    var revision by remember { mutableStateOf(0) }
    // 本页与模型服务页共用设置导航栈：用户在模型服务页删掉插件档案后返回时，
    // 本页的 remember 快照不会自己更新。挂一个 ON_RESUME 观察者，回来时重新扫一次。
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) revision++
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var busy by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<PjmPluginInstaller.Preview.Ok?>(null) }
    var pendingImportUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var pendingUninstall by remember { mutableStateOf<PjmPluginManifest?>(null) }
    var manageExpanded by remember { mutableStateOf(false) }
    var showAllPlugins by remember { mutableStateOf(false) }
    val installed = remember(revision) { manager.installed() }
    val importFailed = stringResource(R.string.pjm_plugin_import_failed)
    val openFailed = stringResource(R.string.pjm_plugin_open_failed)
    val itemSeparator = stringResource(R.string.plugin_manifest_item_separator)
    val labelSeparator = stringResource(R.string.plugin_label_separator)
    val importSuccess = stringResource(R.string.pjm_plugin_import_success)
    val cannotReadFile = stringResource(R.string.plugin_install_cannot_read_file)

    fun reportImport(result: PjmPluginInstaller.Result) {
        revision++
        when (result) {
            is PjmPluginInstaller.Result.Ok -> AppNoticeBus.success(title = importSuccess + labelSeparator + result.manifest.name)
            is PjmPluginInstaller.Result.Failed -> AppNoticeBus.warning(title = importFailed + labelSeparator + result.reason.asString(context))
        }
    }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            // S22：选中文件后先只读预览包声明，弹窗确认前绝不安装/写盘
            scope.launch {
                busy = true
                val preview =
                    try {
                        context.contentResolver.openInputStream(uri)?.use { stream -> manager.preview(stream) }
                            ?: PjmPluginInstaller.Preview.Failed(UiText.DynamicString(cannotReadFile))
                    } catch (e: Exception) {
                        PjmPluginInstaller.Preview.Failed(UiText.DynamicString(e.message ?: cannotReadFile))
                    }
                busy = false
                when (preview) {
                    is PjmPluginInstaller.Preview.Ok -> {
                        pendingImportUri = uri
                        pendingImport = preview
                    }
                    is PjmPluginInstaller.Preview.Failed -> AppNoticeBus.warning(title = importFailed + labelSeparator + preview.reason.asString(context))
                }
            }
        }

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategory(title = stringResource(R.string.pjm_plugin_section_title)) {
            Column(modifier = Modifier.fillMaxWidth().padding(PjmSpacing.Normal)) {
                TextActionButton(
                    text = stringResource(R.string.pjm_plugin_manage_expand),
                    icon = if (manageExpanded) iconPack.actionChevronDown else iconPack.actionChevron,
                    onClick = { manageExpanded = !manageExpanded },
                )
                if (manageExpanded) {
                    Spacer(Modifier.height(PjmSpacing.Small))
                    Text(
                        text = stringResource(R.string.pjm_plugin_section_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(PjmSpacing.Small))
                    TonalActionButton(
                        text = stringResource(R.string.pjm_plugin_import),
                        icon = iconPack.actionImport,
                        enabled = !busy,
                        onClick = { picker.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) },
                    )
                    Spacer(Modifier.height(PjmSpacing.Tight))
                    PrivatePluginSourcesSection(onInstalled = { revision++ })
                }
            }
        }
        if (installed.isEmpty()) {
            Column(modifier = Modifier.fillMaxWidth().padding(PjmSpacing.ScreenGutter)) {
                PjmEmptyState(
                    icon = iconPack.actionListPlus,
                    title = stringResource(R.string.pjm_plugin_empty_title),
                    description = stringResource(R.string.pjm_plugin_empty_desc),
                )
            }
        } else {
            val collapsedLimit = 2
            val visible = if (showAllPlugins) installed else installed.take(collapsedLimit)
            visible.forEach { manifest ->
                SettingsCategory(title = manifest.name + "  v" + manifest.version) {
                    Column(modifier = Modifier.fillMaxWidth().padding(PjmSpacing.Normal)) {
                        Text(
                            text = manifest.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(PjmSpacing.Tight))
                        Text(
                            text = stringResource(R.string.pjm_plugin_hosts) + labelSeparator + manifest.allowHosts.joinToString(itemSeparator),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        manager.lastError(manifest.id)?.let { error ->
                            Spacer(Modifier.height(PjmSpacing.Tight))
                            Text(
                                text = stringResource(R.string.pjm_plugin_load_error) + labelSeparator + error.asString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(Modifier.height(PjmSpacing.Small))
                        SettingsSwitch(
                            icon = iconPack.actionCheck,
                            title = stringResource(R.string.pjm_plugin_enabled),
                            checked = manager.isEnabled(manifest.id),
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    manager.setEnabled(manifest.id, enabled)
                                    revision++
                                }
                            },
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (manifest.providesAiProvider) {
                                TextActionButton(
                                    text = stringResource(R.string.pjm_plugin_use_in_models),
                                    onClick = {
                                        scope.launch {
                                            val profile = manager.ensureProfile(manifest.id)
                                            if (profile != null) {
                                                revision++
                                                onOpenProviderProfile(profile.id)
                                            } else {
                                                AppNoticeBus.warning(title = openFailed)
                                            }
                                        }
                                    },
                                )
                            }
                            TextActionButton(
                                text = stringResource(R.string.pjm_plugin_uninstall),
                                onClick = { pendingUninstall = manifest },
                            )
                        }
                    }
                }
            }
            if (installed.size > collapsedLimit) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter)) {
                    TextActionButton(
                        text =
                            if (showAllPlugins) {
                                stringResource(R.string.pjm_plugin_show_less)
                            } else {
                                stringResource(R.string.pjm_plugin_show_all, installed.size)
                            },
                        onClick = { showAllPlugins = !showAllPlugins },
                    )
                }
            }
        }
        SettingsBottomSpacer()
    }

    pendingImport?.let { preview ->
        PjmPluginImportConfirmDialog(
            preview = preview,
            existingVersion = installed.firstOrNull { it.id == preview.manifest.id }?.version,
            onDismiss = {
                pendingImport = null
                pendingImportUri = null
            },
            onConfirm = {
                val uri = pendingImportUri
                pendingImport = null
                pendingImportUri = null
                if (uri != null) {
                    scope.launch {
                        busy = true
                        val result =
                            try {
                                context.contentResolver.openInputStream(uri)?.use { stream -> manager.install(stream) }
                                    ?: PjmPluginInstaller.Result.Failed(UiText.DynamicString(cannotReadFile))
                            } catch (e: Exception) {
                                PjmPluginInstaller.Result.Failed(UiText.DynamicString(e.message ?: cannotReadFile))
                            }
                        busy = false
                        reportImport(result)
                    }
                }
            },
        )
    }

    pendingUninstall?.let { manifest ->
        PjmAeroDialog(
            onDismissRequest = { pendingUninstall = null },
            title = stringResource(R.string.pjm_plugin_uninstall),
            confirmButton = {
                DangerConfirmButton(
                    text = stringResource(R.string.pjm_plugin_uninstall),
                    onClick = {
                        pendingUninstall = null
                        scope.launch {
                            manager.uninstall(manifest.id)
                            revision++
                        }
                    },
                )
            },
            dismissButton = {
                TextActionButton(text = stringResource(R.string.ai_cancel), onClick = { pendingUninstall = null })
            },
        ) {
            Text(stringResource(R.string.pjm_plugin_uninstall_confirm, manifest.name))
        }
    }
}

private fun obtainManager(context: Context): PjmPluginManager {
    val entry =
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            com.dhhxfggg.pjm.ui.screen.SettingsAppEntryPoint::class.java,
        )
    return entry.pjmPluginManager()
}
