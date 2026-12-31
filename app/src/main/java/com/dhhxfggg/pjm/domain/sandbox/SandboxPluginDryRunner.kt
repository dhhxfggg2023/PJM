package com.dhhxfggg.pjm.domain.sandbox

import com.dhhxfggg.pjm.domain.agent.host.HostCapabilityBus
import com.dhhxfggg.pjm.domain.agent.host.TaintSet
import com.dhhxfggg.pjm.domain.agent.host.UnavailableHostPlatform
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 插件草稿干跑（test_plugin）：
 * 只跑脚本语法与网络读取，写库/删除动作只做模拟记账，**绝不真正改用户数据**。
 * 没有凭据时不注入占位符；HTTP 401/403 且主机在 credential_hosts 时返回
 * `missingCredentialHost`，供对话内安全凭据卡收集（明文绝不进上下文）。
 */
internal class SandboxPluginDryRunner(
    private val credentials: CredentialSource? = null,
    private val hostFactory: SandboxHostFactory? = null,
) {
    data class Diagnostic(
        val ok: Boolean,
        val kind: String,
        val error: String? = null,
        val stack: String? = null,
        val httpTrace: List<DryRunTrace.Entry> = emptyList(),
        val dryRunActions: List<String> = emptyList(),
        val missingCredentialHost: String? = null,
    )

    fun run(
        plugin: SandboxPlugin,
        sampleInput: String = "{}",
    ): Diagnostic {
        val problems = plugin.validate()
        if (problems.isNotEmpty()) {
            return Diagnostic(ok = false, kind = "MANIFEST", error = problems.joinToString("；"))
        }
        if (plugin.minHostApi > SandboxPlugin.HOST_API_VERSION) {
            return Diagnostic(ok = false, kind = "HOST_API", error = "插件要求宿主 API ${plugin.minHostApi}，当前 ${SandboxPlugin.HOST_API_VERSION}（请升级 PJM 应用）")
        }
        val trace = DryRunTrace()
        val taint = TaintSet()
        val rawFetcher =
            SandboxHttpFetcher(
                policy = SandboxHttpPolicy(allowlist = plugin.normalizedAllowHosts()),
                credentials = credentials,
                credentialScope = plugin.normalizedCredentialHosts(),
            )
        val fetcher = TaintingHttpFetcher(rawFetcher, taint)
        var missingHost: String? = null
        val bridge =
            HostHttpBridge(fetcher) { _, _, _, _, responseJson ->
                val obj = runCatching { Json.parseToJsonElement(responseJson) as? kotlinx.serialization.json.JsonObject }.getOrNull()
                val status = obj?.get("status")?.let { (it as? JsonPrimitive)?.intOrNull } ?: 0
                val finalUrl = obj?.get("url")?.let { (it as? JsonPrimitive)?.content }.orEmpty()
                val bodyText = obj?.get("body")?.let { (it as? JsonPrimitive)?.content }.orEmpty()
                val error = obj?.get("error")?.let { (it as? JsonPrimitive)?.content }
                trace.record(url = DryRunTrace.redact(finalUrl), status = status, contentType = "", body = bodyText, error = error)
                if (status == 401 || status == 403) {
                    val host = runCatching { finalUrl.toHttpUrlOrNull()?.host?.lowercase() }.getOrNull()
                    if (host != null && host in plugin.normalizedCredentialHosts()) missingHost = host
                }
            }
        // 干跑模式下总线只记模拟动作、不写库：真实写操作全部在 dryRun 分支短路。
        val bus =
            HostCapabilityBus(
                pluginId = plugin.id,
                permissions = plugin.permissions,
                platform = hostFactory?.platformFor(plugin) ?: UnavailableHostPlatform,
                allowHosts = plugin.normalizedAllowHosts(),
                taint = taint,
                dryRun = true,
                netFetch = fetcher.asHostNetFetch(),
            )
        val capability = HostCapabilityBridge(bus)
        // 干跑严禁真实写库：脚本里若出现写操作关键字，只记模拟动作，仍照常求值以暴露语法错误。
        val wrapped =
            "\"use strict\";\n" + SandboxHostFacade.SOURCE + "\n" + plugin.script + "\n" +
                "if (typeof run !== 'function') { throw new Error('插件没有定义 run(input)'); }\n" +
                "run(" + JsonPrimitive(sampleInput).toString() + ");"
        return try {
            when (val result = QuickJsEngine.evaluate(wrapped, timeoutMs = plugin.timeoutMs, http = bridge, capability = capability)) {
                is QuickJsEngine.Result.Ok -> {
                    val missing = missingHost
                    Diagnostic(
                        ok = missing == null,
                        kind = if (missing == null) "OK" else "MISSING_CREDENTIAL",
                        error = missing?.let { "主机 $it 需要凭据，请先在对话内补充" },
                        httpTrace = trace.entries,
                        dryRunActions = dryRunActionsOf(plugin.script) + bus.dryRunActions,
                        missingCredentialHost = missing,
                    )
                }
                is QuickJsEngine.Result.Failure ->
                    Diagnostic(
                        ok = false,
                        kind = result.kind.name,
                        error = DryRunTrace.redact(result.message),
                        httpTrace = trace.entries,
                        dryRunActions = dryRunActionsOf(plugin.script) + bus.dryRunActions,
                        missingCredentialHost = missingHost,
                    )
            }
        } finally {
            bus.release()
        }
    }

    /** 纯文本诊断：写操作只提示 wouldXxx，不提供任何真实写入 API。 */
    private fun dryRunActionsOf(script: String): List<String> =
        buildList {
            if ("pjm.cabinet.importUrl" in script) add("wouldImport: 模拟导入（未写库）")
            if ("pjm.cabinet.trash" in script) add("wouldTrash: 模拟软删（未改库）")
            if ("pjm.cabinet.setTags" in script) add("wouldSetTags: 模拟打标（未改库）")
        }
}
