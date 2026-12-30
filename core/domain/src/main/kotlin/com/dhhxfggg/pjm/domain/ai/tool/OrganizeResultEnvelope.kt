package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** 纯 JVM 结果封包：便于 JaCoCo 统计（Robolectric 下 Room 字节码不计入覆盖）。 */
object OrganizeResultEnvelope {
    fun build(
        toolName: String,
        ok: Boolean,
        affected: Int,
        batchId: String,
        error: String?,
    ): ToolEnvelope =
        if (!ok) {
            ToolEnvelope.Error(toolName = toolName, message = error ?: "操作未生效")
        } else {
            ToolEnvelope.Ok(
                toolName = toolName,
                payload =
                    buildJsonObject {
                        put("affected", JsonPrimitive(affected))
                        put("batchId", JsonPrimitive(batchId))
                    },
            )
        }
}
