package com.dhhxfggg.pjm.domain.sandbox

import com.dhhxfggg.pjm.domain.agent.host.HostCapabilityBus
import com.dhhxfggg.pjm.domain.agent.host.TaintSet
import com.dhhxfggg.pjm.domain.agent.host.UnavailableHostPlatform
import kotlinx.serialization.json.JsonPrimitive

/**
 * 按 manifest 执行一个插件。
 *
 * ### 权限从声明派生，不是运行期判断
 * 每个插件跑在自己的 [SandboxHttpPolicy] 与 credentialScope 里：
 * 主机白名单来自 manifest 的 allow_hosts，凭据范围来自 credential_hosts。
 * 脚本拿不到比声明更多的东西 —— 它甚至不知道别的域存在。
 * `pjm.*` 宿主能力总线按 manifest 的 permissions 逐项校验，未声明的直接拒绝。
 *
 * ### 入口约定
 * 脚本必须定义 `run(input)`，返回字符串。这样宿主只需要一个稳定的调用点，
 * 不必去猜脚本里的变量名。
 */
internal class SandboxPluginRunner(
    private val credentials: CredentialSource? = null,
    /** 生产由 Hilt 注入平台适配器；null 表示只有纯工具能力（设备测试/无应用进程） */
    private val hostFactory: SandboxHostFactory? = null,
) {
    sealed interface Outcome {
        data class Ok(
            val output: String,
        ) : Outcome

        data class Failed(
            val reason: String,
        ) : Outcome
    }

    fun run(
        plugin: SandboxPlugin,
        input: String = "{}",
        timeoutMs: Int = SandboxHttpPolicy.RUN_TIMEOUT_MS,
    ): Outcome {
        val problems = plugin.validate()
        if (problems.isNotEmpty()) {
            return Outcome.Failed("插件声明不合法：" + problems.joinToString("；"))
        }
        if (plugin.minHostApi > SandboxPlugin.HOST_API_VERSION) {
            return Outcome.Failed("插件要求宿主 API ${plugin.minHostApi}，当前宿主 API ${SandboxPlugin.HOST_API_VERSION}，请升级 PJM 应用")
        }

        val taint = TaintSet()
        val rawFetcher =
            SandboxHttpFetcher(
                policy = SandboxHttpPolicy(allowlist = plugin.normalizedAllowHosts()),
                credentials = credentials,
                credentialScope = plugin.normalizedCredentialHosts(),
            )
        val fetcher = TaintingHttpFetcher(rawFetcher, taint)
        val bridge = HostHttpBridge(fetcher)
        val bus =
            HostCapabilityBus(
                pluginId = plugin.id,
                permissions = plugin.permissions,
                platform = hostFactory?.platformFor(plugin) ?: UnavailableHostPlatform,
                allowHosts = plugin.normalizedAllowHosts(),
                taint = taint,
                netFetch = fetcher.asHostNetFetch(),
            )
        val capability = HostCapabilityBridge(bus)

        // 入口包装：脚本只负责定义 run()，调用与结果序列化在这里统一做。
        val wrapped =
            """
            "use strict";
            """.trimIndent() + "\n" + SandboxHostFacade.SOURCE + "\n" + plugin.script + "\n" +
                """
                if (typeof run !== 'function') { throw new Error('插件没有定义 run(input)'); }
                run(""" + JsonPrimitive(input).toString() +
                """
                );
                """.trimIndent()

        return try {
            when (val result = QuickJsEngine.evaluate(wrapped, timeoutMs = timeoutMs, http = bridge, capability = capability)) {
                is QuickJsEngine.Result.Ok -> Outcome.Ok(result.value)
                is QuickJsEngine.Result.Failure ->
                    Outcome.Failed(
                        when (result.kind) {
                            QuickJsEngine.Result.Kind.TIMEOUT -> "插件执行超时"
                            QuickJsEngine.Result.Kind.OOM -> "插件超出内存上限"
                            QuickJsEngine.Result.Kind.ERROR -> result.message
                        },
                    )
            }
        } finally {
            bus.release()
        }
    }
}
