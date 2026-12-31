package com.dhhxfggg.pjm.domain.ai.tool

import javax.inject.Inject
import javax.inject.Singleton

/** 把规范查询与自调试三件套收进同一个能力包。 */
@Singleton
class PluginAuthoringPack
    @Inject
    constructor(
        private val specTool: GetPluginSpecTool,
        private val testTool: TestPluginTool,
        private val inspectTool: InspectPluginTool,
        private val deleteTool: DeletePluginTool,
    ) : CapabilityPack {
        override val id: String = ID
        override val tools: List<AiTool> = listOf(specTool, testTool, inspectTool, deleteTool)

        companion object {
            const val ID = "plugin_authoring"
        }
    }
