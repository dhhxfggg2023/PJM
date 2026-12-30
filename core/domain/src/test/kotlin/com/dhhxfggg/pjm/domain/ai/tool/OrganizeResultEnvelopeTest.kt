package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯 JVM 单测：整理工具结果封包（计入 JaCoCo 覆盖率）。 */
class OrganizeResultEnvelopeTest {
    @Test
    fun okCarriesAffectedAndBatchId() {
        val env = OrganizeResultEnvelope.build("trash_cabinet_files", true, 3, "b1", null)
        assertTrue(env is ToolEnvelope.Ok)
        val payload = (env as ToolEnvelope.Ok).payload.jsonObject
        assertEquals("3", payload["affected"]?.jsonPrimitive?.content)
        assertEquals("b1", payload["batchId"]?.jsonPrimitive?.content)
    }

    @Test
    fun errorCarriesMessage() {
        val env = OrganizeResultEnvelope.build("trash_cabinet_files", false, 0, "b2", "没有文件")
        assertTrue(env is ToolEnvelope.Error)
        assertEquals("没有文件", (env as ToolEnvelope.Error).message)
    }
}
