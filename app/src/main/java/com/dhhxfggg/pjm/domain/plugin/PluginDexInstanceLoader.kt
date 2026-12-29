package com.dhhxfggg.pjm.domain.plugin

import android.os.Build
import androidx.annotation.RequiresApi
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import dalvik.system.DexClassLoader
import dalvik.system.InMemoryDexClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.nio.ByteBuffer

/**
 * DEX → 反射入口 create(PjmPluginContext) → [PjmPlugin] 的唯一装载实现。
 * 主进程（兼容直载）与独立 `:plugin` 进程共用同一份入口逻辑，避免两条装载路径漂移。
 *
 * 隔离进程（isolatedProcess=true）没有应用 UID，读不到 filesDir 下的 DEX；主进程通过
 * [ParcelFileDescriptor] 只读传入 DEX 字节（[loadFromMemory]），本类用 [InMemoryDexClassLoader] 装载。
 * InMemoryDexClassLoader 自 API 26 起提供，因此 24/25 回退主进程直载（[PluginIsolationPolicy]）。
 */
object PluginDexInstanceLoader {
    fun load(
        pluginDir: File,
        manifest: PjmPluginManifest,
        hostContext: PjmPluginContext,
    ): Result {
        val dexFiles = manifest.dexFiles.map { File(pluginDir, it) }
        if (dexFiles.any { !it.isFile }) return Result.Failed(AiFailureMessages.str(R.string.plugin_ui_plugin_dex_missing))
        // ART（Android 10+）拒绝从带写权限的 dex 加载；升级替换后的新 dex 仍是 0644，每次加载前收紧
        val readonlyError = makeDexReadOnly(dexFiles)
        if (readonlyError != null) return Result.Failed(readonlyError)
        return loadWith(manifest, hostContext) { parent ->
            DexClassLoader(dexFiles.joinToString(File.pathSeparator) { it.absolutePath }, null, null, parent)
        }
    }

    /** 从主进程传入的 DEX 字节装载（隔离进程专用）；parent 为宿主 PjmPluginEntry 的 ClassLoader。 */
    @RequiresApi(27)
    fun loadFromMemory(
        dexBytes: List<ByteArray>,
        manifest: PjmPluginManifest,
        hostContext: PjmPluginContext,
    ): Result {
        if (Build.VERSION.SDK_INT < PluginIsolationPolicy.MIN_ISOLATED_API) {
            return Result.Failed(AiFailureMessages.str(R.string.plugin_ui_plugin_dex_missing))
        }
        if (dexBytes.size != manifest.dexFiles.size || dexBytes.any { it.isEmpty() }) {
            return Result.Failed(AiFailureMessages.str(R.string.plugin_ui_plugin_dex_missing))
        }
        return loadWith(manifest, hostContext) { parent ->
            val buffers =
                dexBytes
                    .map { bytes ->
                        // InMemoryDexClassLoader 要求 direct ByteBuffer，字节数组包装后必须 unchanged
                        ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
                    }.toTypedArray()
            InMemoryDexClassLoader(buffers, parent)
        }
    }

    private fun loadWith(
        manifest: PjmPluginManifest,
        hostContext: PjmPluginContext,
        createLoader: (ClassLoader?) -> ClassLoader,
    ): Result {
        return try {
            val parent = PjmPluginEntry::class.java.classLoader
            val loader = createLoader(parent)
            val entryClass = Class.forName(manifest.entryClass, true, loader)
            val factory = entryClass.getMethod(PjmPluginProtocol.ENTRY_FACTORY, PjmPluginContext::class.java)
            val instance = factory.invoke(null, hostContext) as? PjmPlugin ?: return Result.Failed(AiFailureMessages.str(R.string.plugin_ui_plugin_entry_bad_factory))
            Result.Ok(instance)
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            PjmLogger.w(TAG, "插件入口抛出异常：${manifest.id}", cause)
            Result.Failed(AiFailureMessages.template(R.string.plugin_ui_plugin_entry_threw, AiFailureMessages.lit(cause.message ?: cause.javaClass.simpleName)))
        } catch (e: Throwable) {
            PjmLogger.w(TAG, "插件加载失败：${manifest.id}", e)
            Result.Failed(AiFailureMessages.template(R.string.plugin_ui_plugin_load_failed, AiFailureMessages.lit(e.message ?: e.javaClass.simpleName)))
        }
    }

    fun makeDexReadOnly(dexFiles: List<File>): UiText? {
        for (dex in dexFiles) {
            if (dex.canWrite() && !dex.setWritable(false)) {
                return AiFailureMessages.template(R.string.plugin_ui_plugin_dex_not_readonly, AiFailureMessages.lit(dex.name))
            }
        }
        return null
    }

    sealed interface Result {
        data class Ok(
            val instance: PjmPlugin,
        ) : Result

        data class Failed(
            val reason: UiText,
        ) : Result
    }

    private const val TAG = "PluginDexLoader"
}
