package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.sandbox.PluginPermission
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * 把已安装插件包装成动态能力，随包注册进 [AiToolRegistry]。
 *
 * 动作类别按 manifest 声明的权限取最严一档；名称冲突、超长 id、非法 schema
 * 的条目直接跳过，不让一个坏插件把整张能力表带坏。
 */
internal class DynamicPluginTool(
    val plugin: SandboxPlugin,
    private val schema: String,
    private val onRun: (String) -> String,
) : AiTool {
    override val name: String = "plugin_" + plugin.id.replace('.', '_')

    override val description: String =
        "已安装插件「${plugin.name}」：${plugin.description}" +
            if (plugin.matchUrls.isEmpty()) "" else " 适用地址：${plugin.matchUrls.joinToString(", ")}"

    override val actionClass: AiActionClass = PluginPermission.actionClassOf(plugin.permissions)

    override val parameters: String = schema

    override val timeoutMs: Long = plugin.timeoutMs.toLong().coerceAtMost(SandboxPlugin.MAX_TIMEOUT_MS.toLong())

    override fun outboundPayload(args: Map<String, JsonElement>): String? = (args["input"] as? JsonPrimitive)?.content

    override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
        val input = (args["input"] as? JsonPrimitive)?.content ?: "{}"
        return runCatching { ToolEnvelope.Ok(toolName = name, payload = buildJsonObjectLike(onRun(input))) }
            .getOrElse { ToolEnvelope.Error(toolName = name, message = it.message ?: "插件执行失败") }
    }

    /** 输出统一收成 {"output": ...}，避免插件返回值不是合法 JSON 时破坏工具协议。 */
    private fun buildJsonObjectLike(output: String): kotlinx.serialization.json.JsonObject =
        kotlinx.serialization.json.buildJsonObject {
            put("output", JsonPrimitive(output))
        }
}

/** URL 匹配：把已安装插件的 matchUrls 与用户输入里的地址做前缀/子串匹配。 */
internal fun matchingPluginIds(
    plugins: List<SandboxPlugin>,
    userText: String,
    limit: Int = 8,
): List<String> {
    val lower = userText.lowercase()
    return plugins
        .filter { p -> p.matchUrls.any { pattern -> lower.contains(pattern.lowercase()) } }
        .take(limit.coerceAtLeast(0))
        .map { it.id }
}

/** 动态插件包：构造时读一次登记表，安装/卸载后由调用方重新 [AiToolRegistry.register]。 */
internal class DynamicPluginPack(
    plugins: List<SandboxPlugin>,
    private val onRun: (SandboxPlugin, String) -> String,
) : CapabilityPack {
    override val id: String = ID
    override val tools: List<AiTool> =
        plugins.mapNotNull { plugin ->
            val toolName = "plugin_" + plugin.id.replace('.', '_')
            if (toolName.length > 64 || plugin.validate().isNotEmpty()) return@mapNotNull null
            val schema =
                plugin.inputSchema ?: ToolParameters.objectSchema(
                    mapOf("input" to prop(ToolParameters.Type.STRING, "传给插件 run(input) 的 JSON 字符串")),
                    required = listOf("input"),
                )
            DynamicPluginTool(plugin, schema) { input -> onRun(plugin, input) }
        }

    companion object {
        const val ID = "dynamic_plugins"

        fun fromStore(
            store: SandboxPluginStore,
            onRun: (SandboxPlugin, String) -> String,
        ): DynamicPluginPack = DynamicPluginPack(store.installed(), onRun)
    }
}
