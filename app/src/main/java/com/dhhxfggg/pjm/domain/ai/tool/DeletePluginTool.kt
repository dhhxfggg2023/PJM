package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeletePluginTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "delete_plugin"
        override val description: String = "卸载一个已安装插件（需 SYSTEM 级逐次确认）。"
        override val actionClass: AiActionClass = AiActionClass.SYSTEM
        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf("id" to prop(ToolParameters.Type.STRING, "插件 id")),
                required = listOf("id"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val id = args["id"]?.let { (it as? JsonPrimitive)?.content }.orEmpty()
            if (SandboxPluginStore(context).find(id) == null) {
                return ToolEnvelope.Error(toolName = name, message = "没有安装这个插件：$id")
            }
            SandboxPluginStore(context).uninstall(id)
            return ToolEnvelope.Ok(toolName = name, payload = buildJsonObject { put("deleted", JsonPrimitive(id)) })
        }
    }
