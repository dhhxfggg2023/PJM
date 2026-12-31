package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.domain.agent.host.hostPlatformOrNull
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import com.dhhxfggg.pjm.domain.sandbox.SandboxHostFactory
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginRunner
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import com.dhhxfggg.pjm.domain.util.PjmLogger

/** 启动时把已安装插件注册为动态能力，避免继续膨胀 MainApplication。 */
fun registerDynamicPlugins(
    context: Context,
    registry: AiToolRegistry,
) {
    runCatching {
        val installed = SandboxPluginStore(context).installed()
        com.dhhxfggg.pjm.domain.ai.PluginHintRegistry
            .update(installed)
        val packs =
            DynamicPluginPack.fromStore(SandboxPluginStore(context)) { plugin, input ->
                val hostFactory = SandboxHostFactory { hostPlatformOrNull(context) }
                when (val outcome = SandboxPluginRunner(SandboxCredentialStore(context), hostFactory).run(plugin, input, plugin.timeoutMs)) {
                    is SandboxPluginRunner.Outcome.Ok -> outcome.output
                    is SandboxPluginRunner.Outcome.Failed -> "插件运行失败：" + outcome.reason
                }
            }
        registry.register(packs)
    }.onFailure { PjmLogger.w("DynamicPlugins", "动态插件注册失败：" + it.message, it) }
}
