package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.domain.agent.host.hostPlatformOrNull
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import com.dhhxfggg.pjm.domain.sandbox.SandboxHostFactory
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginCodec
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginDryRunner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TestPluginTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AiTool {
        override val name: String = "test_plugin"
        override val description: String =
            "干跑一份插件草稿（不安装、不写库），返回语法诊断、HTTP trace 与模拟写动作。" +
                "安装前务必先用它自测。"
        override val actionClass: AiActionClass = AiActionClass.DOWNLOAD
        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "manifest" to prop(ToolParameters.Type.STRING, "插件 manifest JSON 文本"),
                    "sampleInput" to prop(ToolParameters.Type.STRING, "传给 run(input) 的样例 JSON（默认 {}）"),
                ),
                required = listOf("manifest"),
            )

        override fun outboundPayload(args: Map<String, JsonElement>): String? = (args["sampleInput"] as? JsonPrimitive)?.content

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val raw = args["manifest"]?.let { (it as? JsonPrimitive)?.content }.orEmpty()
            val plugin =
                when (val parsed = SandboxPluginCodec.decode(raw)) {
                    is SandboxPluginCodec.Parsed.Invalid ->
                        return ToolEnvelope.Ok(
                            toolName = name,
                            payload =
                                buildJsonObject {
                                    put("ok", JsonPrimitive(false))
                                    put("kind", JsonPrimitive("MANIFEST"))
                                    put("error", JsonPrimitive(parsed.problem))
                                },
                        )
                    is SandboxPluginCodec.Parsed.Ok -> parsed.plugin
                }
            val sample = args["sampleInput"]?.let { (it as? JsonPrimitive)?.content } ?: "{}"
            val hostFactory = SandboxHostFactory { hostPlatformOrNull(context) }
            val diag = SandboxPluginDryRunner(SandboxCredentialStore(context), hostFactory).run(plugin, sample)
            return ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("ok", JsonPrimitive(diag.ok))
                        put("kind", JsonPrimitive(diag.kind))
                        diag.error?.let { put("error", JsonPrimitive(it)) }
                        diag.stack?.let { put("stack", JsonPrimitive(it)) }
                        diag.missingCredentialHost?.let { put("missingCredentialHost", JsonPrimitive(it)) }
                        put(
                            "httpTrace",
                            buildJsonArray {
                                diag.httpTrace.forEach { e ->
                                    add(
                                        buildJsonObject {
                                            put("url", JsonPrimitive(e.url))
                                            put("status", JsonPrimitive(e.status))
                                            put("contentType", JsonPrimitive(e.contentType))
                                            put("bodySnippet", JsonPrimitive(e.bodySnippet))
                                            e.error?.let { put("error", JsonPrimitive(it)) }
                                        },
                                    )
                                }
                            },
                        )
                        put("dryRunActions", buildJsonArray { diag.dryRunActions.forEach { add(JsonPrimitive(it)) } })
                    },
            )
        }
    }
