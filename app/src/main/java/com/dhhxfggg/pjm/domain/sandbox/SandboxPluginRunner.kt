package com.dhhxfggg.pjm.domain.sandbox

import kotlinx.serialization.json.JsonPrimitive

/**
 * 按 manifest 执行一个插件。
 *
 * ### 权限从声明派生，不是运行期判断
 * 每个插件跑在自己的 [SandboxHttpPolicy] 与 credentialScope 里：
 * 主机白名单来自 manifest 的 allow_hosts，凭据范围来自 credential_hosts。
 * 脚本拿不到比声明更多的东西 —— 它甚至不知道别的域存在。
 *
 * ### 入口约定
 * 脚本必须定义 `run(input)`，返回字符串。这样宿主只需要一个稳定的调用点，
 * 不必去猜脚本里的变量名。
 */
internal class SandboxPluginRunner(
    private val credentials: CredentialSource? = null,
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

        val fetcher =
            SandboxHttpFetcher(
                policy = SandboxHttpPolicy(allowlist = plugin.normalizedAllowHosts()),
                credentials = credentials,
                credentialScope = plugin.normalizedCredentialHosts(),
            )
        val bridge = HostHttpBridge(fetcher)

        // 入口包装：脚本只负责定义 run()，调用与结果序列化在这里统一做。
        val wrapped =
            """
            "use strict";
            """.trimIndent() + "\n" + plugin.script + "\n" +
                """
                if (typeof run !== 'function') { throw new Error('插件没有定义 run(input)'); }
                run(""" + JsonPrimitive(input).toString() +
                """
                );
                """.trimIndent()

        return when (val result = QuickJsEngine.evaluate(wrapped, timeoutMs = timeoutMs, http = bridge)) {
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
    }
}
