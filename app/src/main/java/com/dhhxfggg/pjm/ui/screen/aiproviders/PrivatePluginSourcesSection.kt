package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifestCodec
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProtocol
import com.dhhxfggg.pjm.domain.plugin.PrivatePluginAsset
import com.dhhxfggg.pjm.domain.plugin.PrivatePluginSource
import com.dhhxfggg.pjm.domain.plugin.PrivatePluginSourceClient
import com.dhhxfggg.pjm.domain.plugin.PrivatePluginSourceRules
import com.dhhxfggg.pjm.domain.plugin.PrivatePluginSourceStore
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.screen.SettingsCategory
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 私有插件源管理区：添加/移除 GitHub 私有仓库源、检查更新、下载并在展示 manifest 后安装。
 *
 * 令牌只经 [PrivatePluginSourceStore] 加密持久化，仅发给 `api.github.com`；
 * 安装前先解析 `plugin.json` 给用户看声明，绝不静默安装远程 DEX。
 */
@Composable
internal fun PrivatePluginSourcesSection(
    onInstalled: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val iconPack = rememberIconPack()
    val store = remember(context) { PrivatePluginSourceStore(context) }
    val client = remember { PrivatePluginSourceClient() }
    val manager = remember(context) { obtainManager(context) }
    var sources by remember { mutableStateOf(store.sources()) }
    var showAdd by remember { mutableStateOf(false) }
    var repo by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var assets by remember { mutableStateOf<List<PrivatePluginAsset>>(emptyList()) }
    var pendingAsset by remember { mutableStateOf<PrivatePluginAsset?>(null) }
    var pendingManifest by remember { mutableStateOf<PjmPluginManifest?>(null) }
    var pendingFile by remember { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }

    val failMsg = stringResource(R.string.pjm_plugin_import_failed)
    val okMsg = stringResource(R.string.pjm_plugin_import_success)
    val tokenRequiredMsg = stringResource(R.string.pjm_private_source_token_required)
    val badRepoMsg = stringResource(R.string.pjm_private_source_bad_repo)
    val noKeyStoreMsg = stringResource(R.string.pjm_private_source_keystore_unavailable)
    val connectedMsg = stringResource(R.string.pjm_private_source_connected)
    val noAssetsMsg = stringResource(R.string.pjm_private_source_no_assets)
    val cancelMsg = stringResource(R.string.ai_cancel)

    fun refreshSources() {
        sources = store.sources()
    }

    val prefixFail = failMsg + " "

    fun noticeError(message: String) {
        AppNoticeBus.warning(title = prefixFail + message)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategory(title = stringResource(R.string.pjm_private_sources)) {
            Column(modifier = Modifier.fillMaxWidth().padding(PjmSpacing.Normal)) {
                Text(
                    text = stringResource(R.string.pjm_private_sources_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(PjmSpacing.Small))
                TonalActionButton(
                    text = stringResource(R.string.pjm_private_source_check),
                    icon = iconPack.actionImport,
                    enabled = !busy && sources.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            busy = true
                            val found = mutableListOf<PrivatePluginAsset>()
                            for (src in sources) {
                                val pat = store.revealToken(src.id)
                                if (pat == null) {
                                    noticeError(tokenRequiredMsg)
                                    continue
                                }
                                when (val res = withContext(Dispatchers.IO) { client.listAssets(src, pat) }) {
                                    is PrivatePluginSourceClient.Result.Ok -> found.addAll(res.data)
                                    is PrivatePluginSourceClient.Result.Failed -> noticeError(res.message)
                                }
                            }
                            assets = found
                            busy = false
                            if (found.isEmpty()) {
                                AppNoticeBus.info(title = noAssetsMsg)
                            }
                        }
                    },
                )
                Spacer(Modifier.height(PjmSpacing.Tight))
                TonalActionButton(
                    text = stringResource(R.string.pjm_private_source_add),
                    icon = iconPack.actionListPlus,
                    enabled = !busy,
                    onClick = {
                        formError = null
                        showAdd = true
                    },
                )
                sources.forEach { src ->
                    Spacer(Modifier.height(PjmSpacing.Tight))
                    Text(
                        text = src.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextActionButton(
                        text = stringResource(R.string.pjm_private_source_remove),
                        onClick = {
                            store.remove(src.id)
                            refreshSources()
                        },
                    )
                }
                assets.forEach { asset ->
                    Spacer(Modifier.height(PjmSpacing.Tight))
                    Text(
                        text = asset.name + " · " + asset.tagName,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextActionButton(
                        text = stringResource(R.string.pjm_private_source_install),
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val src = sources.firstOrNull { it.id == asset.sourceId }
                                val pat = src?.let { store.revealToken(it.id) }
                                if (src == null || pat == null) {
                                    busy = false
                                    noticeError(tokenRequiredMsg)
                                    return@launch
                                }
                                val tmp = File(context.cacheDir, "pps_" + asset.assetId + ".pjmplugin")
                                when (val res = withContext(Dispatchers.IO) { client.downloadAsset(src, pat, asset, tmp) }) {
                                    is PrivatePluginSourceClient.Result.Failed -> {
                                        busy = false
                                        noticeError(res.message)
                                    }
                                    is PrivatePluginSourceClient.Result.Ok -> {
                                        val parsed = withContext(Dispatchers.IO) { readManifest(tmp) }
                                        busy = false
                                        if (parsed == null) {
                                            noticeError("plugin.json")
                                        } else {
                                            pendingAsset = asset
                                            pendingManifest = parsed
                                            pendingFile = tmp
                                        }
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    if (showAdd) {
        PjmAeroDialog(
            onDismissRequest = { showAdd = false },
            title = stringResource(R.string.pjm_private_source_add),
            confirmButton = {
                TonalActionButton(
                    text = stringResource(R.string.pjm_private_source_save),
                    enabled = !busy,
                    onClick = {
                        val parsed = PrivatePluginSourceRules.parseRepo(repo)
                        if (parsed == null) {
                            formError = badRepoMsg
                            return@TonalActionButton
                        }
                        if (token.isBlank()) {
                            formError = tokenRequiredMsg
                            return@TonalActionButton
                        }
                        scope.launch {
                            busy = true
                            formError = null
                            // 先测连接，通过后才加密落盘，避免错误令牌/仓库留下坏配置
                            val src = PrivatePluginSource(id = "", owner = parsed.first, repo = parsed.second)
                            val res =
                                withContext(Dispatchers.IO) {
                                    client.listAssets(src, token.trim())
                                }
                            when (res) {
                                is PrivatePluginSourceClient.Result.Ok -> {
                                    val saved = store.save(parsed.first, parsed.second, token, label)
                                    busy = false
                                    if (!saved) {
                                        formError = noKeyStoreMsg
                                        return@launch
                                    }
                                    AppNoticeBus.success(title = connectedMsg)
                                    repo = ""
                                    label = ""
                                    token = ""
                                    refreshSources()
                                    showAdd = false
                                }
                                is PrivatePluginSourceClient.Result.Failed -> {
                                    busy = false
                                    formError = res.message
                                }
                            }
                        }
                    },
                )
            },
            dismissButton = {
                TextActionButton(text = cancelMsg, onClick = { showAdd = false })
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                PjmTextField(value = repo, onValueChange = { repo = it }, label = stringResource(R.string.pjm_private_source_repo), modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(PjmSpacing.Tight))
                PjmTextField(value = label, onValueChange = { label = it }, label = stringResource(R.string.pjm_private_source_label), modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(PjmSpacing.Tight))
                PjmTextField(value = token, onValueChange = { token = it }, label = stringResource(R.string.pjm_private_source_token), modifier = Modifier.fillMaxWidth())
                formError?.let { err ->
                    Spacer(Modifier.height(PjmSpacing.Tight))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }

    val manifest = pendingManifest
    val file = pendingFile
    val asset = pendingAsset
    if (manifest != null && file != null && asset != null) {
        PjmAeroDialog(
            onDismissRequest = {
                pendingManifest = null
                pendingFile = null
                pendingAsset = null
            },
            title = stringResource(R.string.pjm_private_source_confirm_title),
            confirmButton = {
                TonalActionButton(
                    text = stringResource(R.string.pjm_private_source_install),
                    onClick = {
                        scope.launch {
                            busy = true
                            val result = withContext(Dispatchers.IO) { file.inputStream().use { manager.install(it) } }
                            busy = false
                            pendingManifest = null
                            pendingFile = null
                            pendingAsset = null
                            when (result) {
                                is PjmPluginInstaller.Result.Ok -> {
                                    AppNoticeBus.success(title = okMsg + " " + result.manifest.name)
                                    onInstalled()
                                }
                                is PjmPluginInstaller.Result.Failed -> noticeError(result.reason.asString(context))
                            }
                        }
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = cancelMsg,
                    onClick = {
                        pendingManifest = null
                        pendingFile = null
                        pendingAsset = null
                    },
                )
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(manifest.name + " v" + manifest.version, style = MaterialTheme.typography.titleMedium)
                Text(manifest.description, style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(R.string.pjm_plugin_hosts) + ": " + manifest.allowHosts.joinToString(", "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    asset.name + " · " + asset.tagName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun readManifest(file: File): PjmPluginManifest? =
    runCatching {
        java.util.zip.ZipFile(file).use { zip ->
            val entry = zip.getEntry(PjmPluginProtocol.MANIFEST_FILE) ?: return null
            val raw = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            when (val parsed = PjmPluginManifestCodec.decode(raw)) {
                is PjmPluginManifestCodec.Parsed.Ok -> parsed.manifest
                is PjmPluginManifestCodec.Parsed.Invalid -> null
            }
        }
    }.getOrNull()

private fun obtainManager(context: android.content.Context): PjmPluginManager =
    EntryPointAccessors
        .fromApplication(
            context.applicationContext,
            com.dhhxfggg.pjm.ui.screen.SettingsAppEntryPoint::class.java,
        ).pjmPluginManager()
