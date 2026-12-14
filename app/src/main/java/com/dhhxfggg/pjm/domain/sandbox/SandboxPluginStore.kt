package com.dhhxfggg.pjm.domain.sandbox

import android.content.Context
import androidx.core.content.edit
import com.dhhxfggg.pjm.domain.util.PjmLogger

/**
 * 已安装插件的登记表。
 *
 * ### 为什么存整份 manifest 而不是只存 id
 * 用户下次打开插件列表时，要能重新看到「这个插件能访问哪些域」。
 * 只存 id 的话，权限清单得回源码里找，而那正是用户审批时最需要看的东西。
 *
 * ### 安装即审批
 * [install] 是唯一写入入口，调用它就意味着用户已经看过 manifest。
 * 所以这里不再做二次确认 —— 确认发生在 UI，且只发生一次。
 */
internal class SandboxPluginStore(
    private val context: Context,
) {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** 全部已安装插件；解析失败的条目跳过而不是整体失败 */
    fun installed(): List<SandboxPlugin> =
        prefs
            .all
            .keys
            .filter { it.startsWith(PREFIX) }
            .mapNotNull { key ->
                val raw = prefs.getString(key, null) ?: return@mapNotNull null
                when (val parsed = SandboxPluginCodec.decode(raw)) {
                    is SandboxPluginCodec.Parsed.Ok -> parsed.plugin
                    is SandboxPluginCodec.Parsed.Invalid -> {
                        // 一条坏了不该让整个列表消失：用户会以为插件全没了。
                        // 但也不能静默：坏条目的权限清单读不出来，留着它等于
                        // 让一个「不知道能访问什么」的东西留在已装列表里。
                        PjmLogger.w("SandboxPluginStore", "插件条目解析失败：" + key + "（" + parsed.problem + "）")
                        null
                    }
                }
            }.sortedBy { it.name }

    fun find(id: String): SandboxPlugin? = installed().firstOrNull { it.id == id }

    /**
     * 安装（或升级）一个插件。
     *
     * @return 失败原因；null 表示成功
     */
    fun install(plugin: SandboxPlugin): String? {
        val problems = plugin.validate()
        if (problems.isNotEmpty()) return problems.joinToString("；")
        val encoded = SandboxPluginCodec.encode(plugin)
        prefs.edit { putString(PREFIX + plugin.id, encoded) }
        return null
    }

    fun uninstall(id: String) {
        prefs.edit { remove(PREFIX + id) }
    }

    private companion object {
        const val PREFS = "sandbox_plugins"
        const val PREFIX = "plugin."
    }
}
