package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.capability.AppActionRegistry
import com.dhhxfggg.pjm.domain.capability.AppActionResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** 列出应用能力：设置页能做的动作，AI 先在这里发现。 */
@Singleton
class ListAppActionsTool
    @Inject
    constructor(
        private val registry: AppActionRegistry,
    ) : AiTool {
        override val name: String = "list_app_actions"

        override val description: String =
            "列出应用能力（设置/动作）。先用它发现能力，再用 get_app_action 读当前状态、run_app_action 执行。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String = ToolParameters.empty()

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val payload =
                buildJsonArray {
                    registry.all().forEach { action ->
                        val d = action.descriptor
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(d.id))
                                put("title", JsonPrimitive(d.title))
                                put("description", JsonPrimitive(d.description))
                                put("parameters", Json.parseToJsonElement(d.parameters))
                                put("readOnly", JsonPrimitive(d.readOnly))
                                put("actionClass", JsonPrimitive(d.actionClass.name))
                            },
                        )
                    }
                }
            return ToolEnvelope.Ok(toolName = name, payload = payload)
        }
    }

/** 读一个应用能力的当前状态；不产生副作用。 */
@Singleton
class GetAppActionTool
    @Inject
    constructor(
        private val registry: AppActionRegistry,
    ) : AiTool {
        override val name: String = "get_app_action"

        override val description: String = "读取一个应用能力的当前状态。id 来自 list_app_actions。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf("id" to prop(ToolParameters.Type.STRING, "能力 id，例如 transfer.server")),
                required = listOf("id"),
            )

        override fun outboundPayload(args: Map<String, JsonElement>): String? = listOfNotNull(args["arguments"]?.toString(), args["id"]?.toString()).joinToString(" ")

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val id = args["id"]?.let { (it as? JsonPrimitive)?.content }?.trim().orEmpty()
            val action = registry.byId(id) ?: return ToolEnvelope.Error(toolName = name, message = "没有这个能力：$id")
            return runCatching { action.read() }
                .fold(
                    onSuccess = { state ->
                        ToolEnvelope.Ok(
                            toolName = name,
                            payload =
                                buildJsonObject {
                                    put("id", JsonPrimitive(action.descriptor.id))
                                    put("title", JsonPrimitive(action.descriptor.title))
                                    put("state", state)
                                },
                        )
                    },
                    onFailure = { error -> ToolEnvelope.Error(toolName = name, message = error.message ?: "读取失败") },
                )
        }
    }

/** 执行一个应用能力；动作类别统一按 SETTINGS 走闸门，具体能力自己再做参数校验。 */
@Singleton
class RunAppActionTool
    @Inject
    constructor(
        private val registry: AppActionRegistry,
    ) : AiTool {
        override val name: String = "run_app_action"

        override val description: String =
            "执行一个应用能力（设置/动作）。id 来自 list_app_actions；arguments 是 JSON 对象字符串。"

        override val actionClass: AiActionClass = AiActionClass.SETTINGS

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "id" to prop(ToolParameters.Type.STRING, "能力 id，例如 transfer.server"),
                    "arguments" to prop(ToolParameters.Type.STRING, "JSON 对象字符串，例如 {\"enabled\":true}；无参数写 {}"),
                ),
                required = listOf("id"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val id = args["id"]?.let { (it as? JsonPrimitive)?.content }?.trim().orEmpty()
            val action = registry.byId(id) ?: return ToolEnvelope.Error(toolName = name, message = "没有这个能力：$id")
            if (action.descriptor.readOnly) return ToolEnvelope.Error(toolName = name, message = "${action.descriptor.id} 是只读能力")
            val raw = args["arguments"]?.let { (it as? JsonPrimitive)?.content }?.trim().orEmpty()
            val arguments =
                if (raw.isEmpty()) {
                    emptyMap()
                } else {
                    runCatching { Json.parseToJsonElement(raw).jsonObject.toMap() }
                        .getOrElse { error ->
                            return ToolEnvelope.Error(toolName = name, message = "arguments 不是 JSON 对象：${error.message}")
                        }
                }
            return when (val result = action.execute(arguments)) {
                is AppActionResult.Ok ->
                    ToolEnvelope.Ok(
                        toolName = name,
                        payload =
                            buildJsonObject {
                                put("id", JsonPrimitive(action.descriptor.id))
                                put("message", JsonPrimitive(result.message))
                                result.state?.let { put("state", it) }
                            },
                    )
                is AppActionResult.Failed -> ToolEnvelope.Error(toolName = name, message = result.message)
            }
        }
    }

/** 能力控制包：把「发现/读取/执行应用能力」装成一组工具。 */
@Singleton
class AppControlPack
    @Inject
    constructor(
        private val listTool: ListAppActionsTool,
        private val getTool: GetAppActionTool,
        private val runTool: RunAppActionTool,
    ) : CapabilityPack {
        override val id: String = ID

        override val tools: List<AiTool> = listOf(listTool, getTool, runTool)

        companion object {
            const val ID = "app_control"
        }
    }
