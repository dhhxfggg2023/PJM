package com.dhhxfggg.pjm.domain.plugin.ipc

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifestCodec
import com.dhhxfggg.pjm.domain.plugin.PluginDexInstanceLoader
import com.dhhxfggg.pjm.domain.plugin.PluginEmptyResultException
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 运行在独立 `:plugin` 进程内的插件宿主服务。
 *
 * 职责：用 [PluginDexInstanceLoader] 装载 DEX，把 Binder 上下文桥（[RemotePjmPluginContext]）
 * 作为 `create(context)` 参数传给插件；所有 `chat.*` / `models.*` 调用都在本进程执行。
 * 插件崩溃或死循环只会毁掉 `:plugin` 进程，主进程 UI、数据库与播放不受影响。
 *
 * 进程内只持有一个 `main` 线程（Binder 线程池会并发进入 `openPlugin`/`invokePlugin`）：
 * 全部插件操作串行化，同一插件不会在装载中途被并发调用，也不会出现两个线程同时 `close()`。
 */
class RemotePluginHostService : Service() {
    private class Entry(
        val instance: PjmPlugin,
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private val serial = Any()

    private val binder =
        object : IPjmRemoteHost.Stub() {
            override fun remotePid(): Int = Process.myPid()

            override fun openPlugin(
                manifestJson: String,
                hostBinder: IBinder,
            ): String = synchronized(serial) { ensureLoaded(manifestJson, hostBinder) }

            override fun invokePlugin(
                pluginId: String,
                method: String,
                argsPayload: String,
                hostBinder: IBinder,
            ): String = synchronized(serial) { invokeLocked(pluginId, method, argsPayload, hostBinder) }

            override fun closePlugin(pluginId: String) {
                synchronized(serial) { entries.remove(pluginId)?.let { entry -> runCatching { entry.instance.close() } } }
            }
        }

    private fun invokeLocked(
        pluginId: String,
        method: String,
        argsPayload: String,
        hostBinder: IBinder,
    ): String {
        val ipcDir = ipcDir(applicationContext.cacheDir)
        return try {
            val instance =
                entries[pluginId]?.instance
                    ?: run {
                        // 主进程保证先 open；若调用间隙实例被移除，则按已安装清单尝试重载一次
                        ensureLoadedById(pluginId, hostBinder)
                        entries[pluginId]?.instance ?: throw IllegalStateException("Plugin instance is not loaded in the remote process")
                    }
            val argsJson = RemoteIpcPayload.decode(argsPayload, ipcDir)
            val result = instance.call(method, argsJson)
            RemoteIpcPayload.encode(
                buildJsonObject {
                    put("ok", JsonPrimitive(true))
                    put("result", JsonPrimitive(result))
                }.toString(),
                ipcDir,
            )
        } catch (e: Throwable) {
            // 宿主自身原因（空结果、远端加载失败）走类型化 UiText；插件/异常原文作为 DynamicString 透传
            val ui: UiText? =
                when (e) {
                    is PluginEmptyResultException -> AiFailureMessages.str(R.string.plugin_ui_empty_result)
                    is RemoteLoadFailure -> e.uiText
                    else -> null
                }
            RemoteIpcPayload.encode(envelopeError(ui, e.message ?: e.javaClass.simpleName), ipcDir)
        }
    }

    private fun ensureLoadedById(
        pluginId: String,
        hostBinder: IBinder,
    ): Boolean {
        val dir = PjmPluginInstaller.inFilesDir(applicationContext.filesDir).dirOf(pluginId)
        val manifestFile = java.io.File(dir, com.dhhxfggg.pjm.domain.plugin.PjmPluginProtocol.MANIFEST_FILE)
        if (!manifestFile.isFile) return false
        val raw = ensureLoaded(manifestFile.readText(Charsets.UTF_8), hostBinder)
        val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
        return (obj?.get("ok") as? JsonPrimitive)?.contentOrNull == "true"
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        synchronized(serial) {
            entries.values.forEach { runCatching { it.instance.close() } }
            entries.clear()
        }
        super.onDestroy()
    }

    private fun ensureLoaded(
        manifestJson: String,
        hostBinder: IBinder,
    ): String {
        val manifest =
            when (val parsed = PjmPluginManifestCodec.decode(manifestJson)) {
                is PjmPluginManifestCodec.Parsed.Ok -> parsed.manifest
                is PjmPluginManifestCodec.Parsed.Invalid -> return envelopeError(parsed.problem, "manifest invalid")
            }
        val bridge = IPjmContextBridge.Stub.asInterface(hostBinder)
        val remoteContext = RemotePjmPluginContext(bridge)
        val pluginDir = PjmPluginInstaller.inFilesDir(applicationContext.filesDir).dirOf(manifest.id)
        return when (val result = PluginDexInstanceLoader.load(pluginDir, manifest, remoteContext)) {
            is PluginDexInstanceLoader.Result.Ok -> {
                val old = entries.put(manifest.id, Entry(result.instance))
                if (old != null && old.instance !== result.instance) runCatching { old.instance.close() }
                buildJsonObject { put("ok", JsonPrimitive(true)) }.toString()
            }
            is PluginDexInstanceLoader.Result.Failed -> envelopeError(result.reason, "plugin load failed")
        }
    }

    /** 远端重载失败：携带类型化原因向上抛，由 [invokeLocked] 封进 envelope */
    private class RemoteLoadFailure(
        val uiText: UiText,
    ) : Exception("remote load failure")

    companion object {
        fun ipcDir(cacheDir: java.io.File): java.io.File = java.io.File(cacheDir, "pjm-ipc")

        private fun envelopeError(
            uiText: UiText?,
            fallback: String,
        ): String =
            buildJsonObject {
                put("ok", JsonPrimitive(false))
                uiText?.let { put("ui", JsonPrimitive(UiTextWire.encode(it))) }
                put("error", JsonPrimitive(fallback))
            }.toString()
    }
}
