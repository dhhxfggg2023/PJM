package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.domain.util.UiText
import java.io.File

/**
 * 主进程内加载插件（供单测与兼容路径使用）；生产环境默认走 `:plugin` 独立进程隔离加载。
 * DEX 装载核心与远端进程共用 [PluginDexInstanceLoader]。
 */
class PjmPluginLoader(
    private val installer: PjmPluginInstaller,
    private val http: PluginHttpBridge,
    private val secureStore: PjmPluginSecureStore,
) {
    fun load(manifest: PjmPluginManifest): Loaded {
        val host = PjmPluginHost(manifest, http, secureStore)
        return when (val r = PluginDexInstanceLoader.load(installer.dirOf(manifest.id), manifest, host)) {
            is PluginDexInstanceLoader.Result.Ok -> Loaded.Ok(r.instance, host)
            is PluginDexInstanceLoader.Result.Failed -> Loaded.Failed(r.reason)
        }
    }

    /** 加载指纹：清单内容 + DEX 文件大小与修改时间（同 id 同名升级包也能识别） */
    fun signatureOf(manifest: PjmPluginManifest): String {
        val dir = installer.dirOf(manifest.id)
        val dexState =
            manifest.dexFiles.joinToString("|") { name ->
                val f = File(dir, name)
                "$name:${f.length()}:${f.lastModified()}"
            }
        return listOf(
            manifest.id,
            manifest.version,
            manifest.name,
            manifest.entryClass,
            manifest.allowHosts.joinToString(","),
            manifest.capabilities.joinToString(","),
            manifest.description,
            dexState,
        ).joinToString("\n")
    }

    internal fun makeDexReadOnly(dexFiles: List<File>): UiText? = PluginDexInstanceLoader.makeDexReadOnly(dexFiles)

    sealed interface Loaded {
        data class Ok(
            val instance: PjmPlugin,
            val host: PjmPluginHost,
        ) : Loaded

        data class Failed(
            val reason: UiText,
        ) : Loaded
    }

    private companion object {
        @Suppress("unused")
        const val TAG = "PjmPluginLoader"
    }
}
