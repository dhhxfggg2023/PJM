package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException

/**
 * 从磁盘加载一个已安装的插件：DEX → [DexClassLoader] → 反射入口 → [PjmPlugin] 实例。
 *
 * 入口类由 manifest `entryClass` 指定，须提供 `public static PjmPlugin create(PjmPluginContext)`。
 * 注意 create 必须是**静态方法**，因此入口类不实现 [PjmPluginEntry] ——
 * 接口方法天生是实例方法，实现了反而会让反射以 null receiver 调用失败。
 * 入口类与方法名都被 `proguard-rules.pro` 精确保留，R8 改名不影响反射查找。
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
        if (dexFiles.any { !it.isFile }) return Loaded.Failed(AiFailureMessages.str(R.string.plugin_ui_plugin_dex_missing))
        // ART（Android 10+）拒绝从带写权限的 dex 加载；插件代码落地后必须只读。
        // 升级替换后的新 dex 仍是 0644，每次加载前重新收紧。
        val readonlyError = makeDexReadOnly(dexFiles)
        if (readonlyError != null) return Loaded.Failed(readonlyError)
        return try {
            val parent = PjmPluginEntry::class.java.classLoader
            // optimizedDirectory 在 API 26+ 已废弃但仍接受；放 cacheDir 子目录供旧系统释放 dexopt 产物。
            val loader = DexClassLoader(dexFiles.joinToString(File.pathSeparator) { it.absolutePath }, null, null, parent)
            val entryClass = Class.forName(manifest.entryClass, true, loader)
            // 契约见 PjmPluginApi：入口提供 public static PjmPlugin create(PjmPluginContext)。
            // create 必须是静态方法，因此入口类**不**实现 PjmPluginEntry（接口方法天生是实例方法）。
            // 反射直接拿静态工厂的返回值作为 PjmPlugin，不再二次调用。
            val factory = entryClass.getMethod(PjmPluginProtocol.ENTRY_FACTORY, PjmPluginContext::class.java)
            val host = PjmPluginHost(manifest, http, secureStore)
            val instance = factory.invoke(null, host) as? PjmPlugin ?: return Loaded.Failed(AiFailureMessages.str(R.string.plugin_ui_plugin_entry_bad_factory))
            Loaded.Ok(instance, host)
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            PjmLogger.w(TAG, "插件入口抛出异常：${manifest.id}", cause)
            Loaded.Failed(AiFailureMessages.template(R.string.plugin_ui_plugin_entry_threw, AiFailureMessages.lit(cause.message ?: cause.javaClass.simpleName)))
        } catch (e: Throwable) {
            // 包含 NoClassDefFoundError / ExceptionInInitializerError / UnsatisfiedLinkError 等 Error：
            // 坏插件的加载失败绝不能拖垮宿主进程。
            PjmLogger.w(TAG, "插件加载失败：${manifest.id}", e)
            Loaded.Failed(AiFailureMessages.template(R.string.plugin_ui_plugin_load_failed, AiFailureMessages.lit(e.message ?: e.javaClass.simpleName)))
        }
    }

    /**
     * 一个已安装插件的加载指纹：清单内容 + DEX 文件的大小与修改时间。
     *
     * 管理器据此判断已加载的提供方是否仍对应当前磁盘上的插件包。只比显示名不够：
     * 同 id 同名的升级包（收窄 allowHosts、换 DEX、修 bug）会被当成「没变化」继续用旧实例。
     */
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

    /** 把 dex 收紧为只读；返回 null 表示全部成功，否则返回可读原因。internal 供回归测试覆盖。 */
    internal fun makeDexReadOnly(dexFiles: List<File>): UiText? {
        for (dex in dexFiles) {
            if (dex.canWrite() && !dex.setWritable(false)) {
                return AiFailureMessages.template(R.string.plugin_ui_plugin_dex_not_readonly, AiFailureMessages.lit(dex.name))
            }
        }
        return null
    }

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
        const val TAG = "PjmPluginLoader"
    }
}
