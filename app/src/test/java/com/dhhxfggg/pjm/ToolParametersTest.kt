package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.tool.ToolParameters
import com.dhhxfggg.pjm.domain.ai.tool.prop
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolParametersTest {
    @Test
    fun objectSchema_producesValidOpenAiShape() {
        val schema =
            ToolParameters.objectSchema(
                properties =
                    mapOf(
                        "path" to prop(ToolParameters.Type.STRING, "库内相对路径"),
                        "limit" to prop(ToolParameters.Type.INTEGER, "条数"),
                    ),
                required = listOf("path"),
            )
        val root = Json.parseToJsonElement(schema).jsonObject
        assertEquals("object", root["type"]?.jsonPrimitive?.content)
        val props = root["properties"]!!.jsonObject
        assertEquals("string", props["path"]!!.jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("库内相对路径", props["path"]!!.jsonObject["description"]?.jsonPrimitive?.content)
        assertEquals("integer", props["limit"]!!.jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals(
            "path",
            root["required"]!!
                .jsonArray
                .single()
                .jsonPrimitive
                .content,
        )
    }

    @Test
    fun emptySchema_hasNoPropertiesOrRequired() {
        val root = Json.parseToJsonElement(ToolParameters.empty()).jsonObject
        assertTrue(root["properties"]!!.jsonObject.isEmpty())
        assertTrue(root["required"] == null)
    }

    @Test(expected = IllegalArgumentException::class)
    fun required_referencesMissingProperty_failsAtConstruction() {
        ToolParameters.objectSchema(
            properties = mapOf("path" to prop(ToolParameters.Type.STRING, "路径")),
            required = listOf("paths"), // 拼错：不存在
        )
    }
}
