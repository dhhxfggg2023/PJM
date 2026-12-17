package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.domain.util.PjmLogger
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException

/**
 * 从磁盘加载一个已安装的插件：DEX → [DexClassLoader] → 反射入口 → [PjmPlugin] 实例。
 *
 * 入口类由 manifest `entryClass` 指定，必须实现 [PjmPluginEntry]，并提供
 * `public static PjmPlugin create(PjmPluginContext)`（Kotlin 的 `object` 实现接口 + `@JvmStatic` 即可）。
 * 入口类、接口与方法名都被 `proguard-rules.pro` 精确保留，R8 改名不影响反射查找。
 */
class PjmPluginLoader(
    private val installer: PjmPluginInstaller,
    private val http: PluginHttpBridge,
    private val secureStore: PjmPluginSecureStore,
) {
    /** 加载结果：成功返回 provider（含宿主上下文），失败给出原因 */
    fun load(manifest: PjmPluginManifest): Loaded {
        val dir = installer.dirOf(manifest.id)
        val dexFiles = manifest.dexFiles.map { File(dir, it) }
        if (dexFiles.any { !it.isFile }) return Loaded.Failed("插件文件不完整（DEX 缺失）")
        return try {
            val parent = PjmPluginEntry::class.java.classLoader
            // optimizedDirectory 在 API 26+ 已废弃但仍接受；放 cacheDir 子目录供旧系统释放 dexopt 产物。
            val loader = DexClassLoader(dexFiles.joinToString(File.pathSeparator) { it.absolutePath }, null, null, parent)
            val entryClass = Class.forName(manifest.entryClass, true, loader)
            if (!PjmPluginEntry::class.java.isAssignableFrom(entryClass)) {
                return Loaded.Failed("入口类没有实现 PjmPluginEntry：${manifest.entryClass}")
            }
            val factory = entryClass.getMethod(PjmPluginProtocol.ENTRY_FACTORY, PjmPluginContext::class.java)
            val host = PjmPluginHost(manifest, http, secureStore)
            val entry = factory.invoke(null, host) as? PjmPluginEntry ?: return Loaded.Failed("入口工厂没有返回实例")
            val instance = entry.create(host)
            Loaded.Ok(instance, host)
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            PjmLogger.w(TAG, "插件入口抛出异常：${manifest.id}", cause)
            Loaded.Failed("插件入口抛出异常：${cause.message ?: cause.javaClass.simpleName}")
        } catch (e: Throwable) {
            // 包含 NoClassDefFoundError / ExceptionInInitializerError / UnsatisfiedLinkError 等 Error：
            // 坏插件的加载失败绝不能拖垮宿主进程。
            PjmLogger.w(TAG, "插件加载失败：${manifest.id}", e)
            Loaded.Failed("插件加载失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    sealed interface Loaded {
        data class Ok(
            val instance: PjmPlugin,
            val host: PjmPluginHost,
        ) : Loaded

        data class Failed(
            val reason: String,
        ) : Loaded
    }

    private companion object {
        const val TAG = "PjmPluginLoader"
    }
}
