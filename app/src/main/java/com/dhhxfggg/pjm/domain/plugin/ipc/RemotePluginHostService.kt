package com.dhhxfggg.pjm.domain.plugin.ipc

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifestCodec
import com.dhhxfggg.pjm.domain.plugin.PluginDexInstanceLoader
import com.dhhxfggg.pjm.domain.plugin.PluginEmptyResultException
import com.dhhxfggg.pjm.domain.plugin.PluginIsolationPolicy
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
 *
 * S23：isolatedProcess=true 时没有应用 UID，DEX 由主进程经只读 FD 传入并以内存方式装载；
 * 大参数经 [IPjmContextBridge.readArgsChunk] 从主进程内存分片拉取，大结果登记在
 * [RemoteResultChunks] 由主进程通过 [readResultChunk] 分片取回，全程不碰文件。
 */
class RemotePluginHostService : Service() {
    private class Entry(
        val instance: PjmPlugin,
        val bridge: IPjmContextBridge?,
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private val serial = Any()
    private val resultChunks = RemoteResultChunks()

    private val binder =
        object : IPjmRemoteHost.Stub() {
            override fun remotePid(): Int = Process.myPid()

            override fun openPlugin(
                manifestJson: String,
                hostBinder: IBinder?,
                dexFds: Array<ParcelFileDescriptor?>?,
            ): String = synchronized(serial) { ensureLoaded(manifestJson, hostBinder, dexFds) }

            override fun invokePlugin(
                pluginId: String,
                method: String,
                argsPayload: String,
                hostBinder: IBinder?,
            ): String = synchronized(serial) { invokeLocked(pluginId, method, argsPayload, hostBinder) }

            override fun readResultChunk(
                token: String,
                offset: Int,
                maxChars: Int,
            ): String = resultChunks.read(token, offset, maxChars).orEmpty()

            override fun releaseResult(token: String) {
                resultChunks.release(token)
            }

            override fun closePlugin(pluginId: String) {
                synchronized(serial) { entries.remove(pluginId)?.let { entry -> runCatching { entry.instance.close() } } }
            }
        }

    private fun invokeLocked(
        pluginId: String,
        method: String,
        argsPayload: String,
        hostBinder: IBinder?,
    ): String =
        try {
            val entry =
                entries[pluginId]?.instance?.let { instance ->
                    instance to entries[pluginId]?.bridge
                } ?: run {
                    // 主进程保证先 open；若调用间隙实例被移除，则按已安装清单尝试重载一次
                    ensureLoadedById(pluginId, hostBinder)
                    val e = entries[pluginId] ?: throw IllegalStateException("Plugin instance is not loaded in the remote process")
                    e.instance to e.bridge
                }
            val argsJson = resolveArgs(argsPayload, entry.second, hostBinder)
            val result = entry.first.call(method, argsJson)
            val envelope =
                buildJsonObject {
                    put("ok", JsonPrimitive(true))
                    put("result", JsonPrimitive(result))
                }.toString()
            storeRemoteResult(envelope)
        } catch (e: Throwable) {
            // 宿主自身原因（空结果、远端加载失败）走类型化 UiText；插件/异常原文作为 DynamicString 透传
            val ui: UiText? =
                when (e) {
                    is PluginEmptyResultException -> AiFailureMessages.str(R.string.plugin_ui_empty_result)
                    is RemoteLoadFailure -> e.uiText
                    else -> null
                }
            storeRemoteResult(envelopeError(ui, e.message ?: e.javaClass.simpleName))
        }

    /** 超限结果登记到本进程的只读分片缓存并返回 res: 引用，否则内联返回。 */
    private fun storeRemoteResult(envelope: String): String {
        val ref = RemoteIpcPayload.refForTransport(envelope)
        if (RemoteIpcPayload.isResultRef(ref)) return ref
        val token = resultChunks.store(envelope)
        return RemoteIpcPayload.resultRef(token, envelope.length)
    }

    /** 大参数通过主进程 Binder 回调分片拉取；小参数直接内联，隔离进程全程不碰文件。 */
    private fun resolveArgs(
        payload: String,
        bridge: IPjmContextBridge?,
        hostBinder: IBinder?,
    ): String {
        if (!RemoteIpcPayload.isChunkedRef(payload)) return RemoteIpcPayload.resolveArgs(payload, null)
        val activeBridge = bridge ?: IPjmContextBridge.Stub.asInterface(hostBinder)
        val source =
            object : RemoteIpcPayload.ArgsSource {
                override fun length(): Int = RemoteIpcPayload.resultLength(payload)

                override fun readChunk(
                    offset: Int,
                    maxChars: Int,
                ): String = activeBridge?.readArgsChunk(offset, maxChars).orEmpty()
            }
        return RemoteIpcPayload.resolveArgs(payload, source)
    }

    private fun ensureLoadedById(
        pluginId: String,
        hostBinder: IBinder?,
    ): Boolean {
        // 隔离进程读不到应用私有目录，重载必须由主进程重新发起 openPlugin
        if (PluginIsolationPolicy.isHostServiceIsolated(applicationContext)) return false
        val dir = PjmPluginInstaller.inFilesDir(applicationContext.filesDir).dirOf(pluginId)
        val manifestFile = java.io.File(dir, com.dhhxfggg.pjm.domain.plugin.PjmPluginProtocol.MANIFEST_FILE)
        if (!manifestFile.isFile) return false
        val raw = ensureLoaded(manifestFile.readText(Charsets.UTF_8), hostBinder, null)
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
        hostBinder: IBinder?,
        dexFds: Array<ParcelFileDescriptor?>?,
    ): String {
        val manifest =
            when (val parsed = PjmPluginManifestCodec.decode(manifestJson)) {
                is PjmPluginManifestCodec.Parsed.Ok -> parsed.manifest
                is PjmPluginManifestCodec.Parsed.Invalid -> return envelopeError(parsed.problem, "manifest invalid")
            }
        val bridge = hostBinder?.let { IPjmContextBridge.Stub.asInterface(it) }
        val remoteContext = RemotePjmPluginContext(bridge ?: return envelopeError(null, "context bridge missing"))
        val isolation = PluginIsolationPolicy.isHostServiceIsolated(applicationContext)
        val result =
            if (isolation && Build.VERSION.SDK_INT >= 27) {
                val bytes = readDexBytes(dexFds, manifest.dexFiles.size)
                if (bytes == null) {
                    return envelopeError(AiFailureMessages.str(R.string.plugin_ui_isolated_dex_read_failed), "isolated dex read failed")
                }
                PluginDexInstanceLoader.loadFromMemory(bytes, manifest, remoteContext)
            } else {
                val pluginDir = PjmPluginInstaller.inFilesDir(applicationContext.filesDir).dirOf(manifest.id)
                PluginDexInstanceLoader.load(pluginDir, manifest, remoteContext)
            }
        return when (result) {
            is PluginDexInstanceLoader.Result.Ok -> {
                val old = entries.put(manifest.id, Entry(result.instance, bridge))
                if (old != null && old.instance !== result.instance) runCatching { old.instance.close() }
                buildJsonObject { put("ok", JsonPrimitive(true)) }.toString()
            }
            is PluginDexInstanceLoader.Result.Failed -> envelopeError(result.reason, "plugin load failed")
        }
    }

    private fun readDexBytes(
        fds: Array<ParcelFileDescriptor?>?,
        expected: Int,
    ): List<ByteArray>? {
        if (fds == null || fds.size != expected || fds.any { it == null }) return null
        return runCatching {
            fds.map { fd ->
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
            }
        }.getOrNull()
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
