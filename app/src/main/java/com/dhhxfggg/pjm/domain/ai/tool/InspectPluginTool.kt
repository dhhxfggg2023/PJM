package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.sandbox.PluginPermission
import com.dhhxfggg.pjm.domain.sandbox.PluginPermission.approvalHighlightTextsOf
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InspectPluginTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "inspect_plugin"
        override val description: String = "读取已安装插件的 manifest 与权限清单；不含任何凭据明文。"
        override val actionClass: AiActionClass = AiActionClass.READ_META
        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf("id" to prop(ToolParameters.Type.STRING, "插件 id")),
                required = listOf("id"),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val id = args["id"]?.let { (it as? JsonPrimitive)?.content }.orEmpty()
            val plugin =
                SandboxPluginStore(context).find(id)
                    ?: return ToolEnvelope.Error(toolName = name, message = "没有安装这个插件：$id")
            val highlights = approvalHighlightTextsOf(plugin)
            return ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("id", JsonPrimitive(plugin.id))
                        put("name", JsonPrimitive(plugin.name))
                        put("version", JsonPrimitive(plugin.version))
                        put("permissions", buildJsonArray { plugin.permissions.forEach { add(JsonPrimitive(it)) } })
                        put("allowHosts", buildJsonArray { plugin.normalizedAllowHosts().sorted().forEach { add(JsonPrimitive(it)) } })
                        put("credentialHosts", buildJsonArray { plugin.normalizedCredentialHosts().sorted().forEach { add(JsonPrimitive(it)) } })
                        put("actionClass", JsonPrimitive(PluginPermission.actionClassOf(plugin.permissions).name))
                        put("highlights", buildJsonArray { highlights.forEach { add(JsonPrimitive(it)) } })
                        put("code", JsonPrimitive(plugin.script))
                    },
            )
        }
    }
