package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把插件编写规范交给 AI。
 *
 * ### 为什么做成工具而不是塞进提示词
 * 规范只在「要写插件」时有用，每轮都塞进系统提示是浪费上下文。
 * 做成工具后，模型在能力清单里看到它，需要时自己取。
 *
 * 规范正文由 [SandboxPlugin.AI_SPEC] 提供 —— 它和校验规则同一个所有者，
 * 不会出现文档说可以、实际校验拒绝的漂移。
 */
@Singleton
class GetPluginSpecTool
    @Inject
    constructor() : AiTool {
        override val name: String = "get_plugin_spec"

        override val description: String =
            "获取编写 PJM 插件的规范：manifest 字段、脚本限制、网络出口、凭据占位符与完整示例。" +
                "AI 要写或安装插件时先调用它，按规范产出 manifest。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String = ToolParameters.empty()

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
            ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("spec", JsonPrimitive(SandboxPlugin.AI_SPEC))
                    },
            )
    }

/** 插件能力包：目前只有规范查询；安装与凭据录入的人工审批入口在设置页。 */
@Singleton
class PluginAuthoringPack
    @Inject
    constructor(
        private val specTool: GetPluginSpecTool,
    ) : CapabilityPack {
        override val id: String = ID

        override val tools: List<AiTool> = listOf(specTool)

        companion object {
            const val ID = "plugin_authoring"
        }
    }
