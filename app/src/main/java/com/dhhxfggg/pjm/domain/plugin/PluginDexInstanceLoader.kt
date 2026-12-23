package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException

/**
 * DEX → 反射入口 create(PjmPluginContext) → [PjmPlugin] 的唯一装载实现。
 * 主进程（兼容直载）与独立 `:plugin` 进程共用同一份逻辑，避免两条装载路径漂移。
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
        return try {
            val parent = PjmPluginEntry::class.java.classLoader
            val loader = DexClassLoader(dexFiles.joinToString(File.pathSeparator) { it.absolutePath }, null, null, parent)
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
