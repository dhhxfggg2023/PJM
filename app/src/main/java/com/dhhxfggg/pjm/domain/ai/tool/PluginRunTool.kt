package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginRunner
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 运行一个已安装的插件。
 *
 * ### 为什么动作类别是 DOWNLOAD
 * 插件同时具备两种风险：联网（按 manifest 声明的主机发请求）与执行
 * （任意脚本逻辑）。所以取更严的那一档：[AiActionClass.DOWNLOAD] 的裁决
 * 是「联网」与「修改」里更严的一个 —— 用户关掉联网，插件就不可用；
 * 只允许询问时，每次都要确认。
 *
 * 不能选 [AiActionClass.SEARCH]：那类允许「本会话不再询问」，
 * 而插件能带凭据访问第三方主机，静默放行的代价远高于一次普通检索。
 *
 * 也不能选 [AiActionClass.SEND_OUT]：那类是恒定拒绝，插件将永远无法运行。
 *
 * ### 权限来自 manifest，不是运行期判断
 * 主机白名单与凭据范围都由插件的 manifest 决定（见 [SandboxPluginRunner]），
 * 这个工具只负责把「跑哪个插件、传什么参数」转交过去。
 */
@Singleton
class RunPluginTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "run_plugin"

        override val description: String =
            "运行一个已安装的插件。id 来自 list_plugins；input 是传给插件 run(input) 的 JSON 字符串。" +
                "插件只能访问它安装时声明过的主机。"

        override val actionClass: AiActionClass = AiActionClass.DOWNLOAD

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "id" to prop(ToolParameters.Type.STRING, "插件 id，来自 list_plugins"),
                    "input" to prop(ToolParameters.Type.STRING, "传给插件的参数（JSON 字符串，省略则为 {}）"),
                ),
                required = listOf("id"),
            )

        override val timeoutMs: Long = 30_000L

        /**
         * 插件会把 input 发到它声明的主机，所以 input 就是外发载荷。
         *
         * 少了这条声明，出站审查看不见它 —— 模型可以先把文件正文读进上下文，
         * 再塞进 input 让插件发出去，而「有没有抄文件内容」这一层比对完全失效。
         */
        override fun outboundPayload(args: Map<String, JsonElement>): String? = args["input"]?.let { (it as? JsonPrimitive)?.content }

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val id = args["id"]?.let { (it as? JsonPrimitive)?.content }?.trim().orEmpty()
            if (id.isEmpty()) return ToolEnvelope.Error(toolName = name, message = "缺少 id（插件标识）")

            val plugin =
                SandboxPluginStore(context).find(id)
                    ?: return ToolEnvelope.Error(toolName = name, message = "没有安装这个插件：" + id)
            val input = args["input"]?.let { (it as? JsonPrimitive)?.content } ?: "{}"

            // 插件跑的可能是任意第三方脚本：异常必须收成可读的失败，
            // 而不是让它把整轮对话打断。
            return when (val outcome = SandboxPluginRunner(SandboxCredentialStore(context)).run(plugin, input)) {
                is SandboxPluginRunner.Outcome.Ok ->
                    ToolEnvelope.Ok(
                        toolName = name,
                        payload =
                            buildJsonObject {
                                put("id", JsonPrimitive(plugin.id))
                                put("output", JsonPrimitive(outcome.output))
                            },
                    )
                is SandboxPluginRunner.Outcome.Failed ->
                    ToolEnvelope.Error(toolName = name, message = "插件运行失败：" + outcome.reason)
            }
        }
    }

/** 列出已安装插件：AI 先用它发现能跑什么，再用 [RunPluginTool] 执行。 */
@Singleton
class ListPluginsTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "list_plugins"

        override val description: String = "列出已安装的插件及其可访问的主机。要运行某个插件用 run_plugin。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String = ToolParameters.empty()

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
            ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonArray {
                        SandboxPluginStore(context).installed().forEach { plugin ->
                            add(
                                buildJsonObject {
                                    put("id", JsonPrimitive(plugin.id))
                                    put("name", JsonPrimitive(plugin.name))
                                    put("description", JsonPrimitive(plugin.description))
                                    put(
                                        "allowHosts",
                                        buildJsonArray {
                                            plugin.allowHosts.forEach { add(JsonPrimitive(it)) }
                                        },
                                    )
                                },
                            )
                        }
                    },
            )
    }

/** 插件运行能力包 */
@Singleton
class PluginRunPack
    @Inject
    constructor(
        private val listTool: ListPluginsTool,
        private val runTool: RunPluginTool,
    ) : CapabilityPack {
        override val id: String = ID

        override val tools: List<AiTool> = listOf(listTool, runTool)

        companion object {
            const val ID = "plugin_run"
        }
    }
