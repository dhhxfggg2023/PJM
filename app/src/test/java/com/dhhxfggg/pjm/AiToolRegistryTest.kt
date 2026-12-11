package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.buildToolSpecs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具清单的契约测试。
 *
 * ### 为什么这组断言必须有
 *
 * 工具清单是**发给模型的**东西 —— 它的 JSON 格式错了，模型就调不动工具。
 * 而这类错误的失败方式很安静：请求发出去，服务端返回 200，
 * 模型只是「不调工具」，直接用文字回答 —— 看起来「能用」，其实功能是坏的。
 *
 * 所以清单必须在**发出去之前**就被验一遍。
 */
class AiToolRegistryTest {
    /** 一个假工具：参数 schema 由测试自己给 */
    private class FakeTool(
        override val name: String,
        override val description: String,
        override val parameters: String,
    ) : AiTool {
        override val actionClass: AiActionClass = AiActionClass.READ_META

        override suspend fun execute(args: Map<String, kotlinx.serialization.json.JsonElement>): ToolEnvelope = ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
    }

    private val cabinet =
        FakeTool(
            name = "list_cabinet",
            description = "列出资源柜里的文件",
            parameters =
                """{"type":"object","properties":{"category":{"type":"string"},"limit":{"type":"integer"}}}""",
        )

    private val log =
        FakeTool(
            name = "read_app_log",
            description = "读诊断日志",
            parameters =
                """{"type":"object","properties":{"lines":{"type":"integer"},"keyword":{"type":"string"}}}""",
        )

    @Test
    fun toolSpecs_isValidJsonArray() {
        val specs = buildToolSpecs(listOf(cabinet, log))
        val parsed = Json.parseToJsonElement(specs)
        assertTrue(parsed is JsonArray)
        assertEquals(2, parsed.jsonArray.size)
    }

    @Test
    fun everyTool_hasNameDescriptionAndObjectSchema() {
        val specs = buildToolSpecs(listOf(cabinet, log))
        val entries = Json.parseToJsonElement(specs).jsonArray
        entries.forEach { entry ->
            val function =
                entry.jsonObject["function"]?.jsonObject
                    ?: error("工具条目缺少 function 字段")
            val name = function["name"]?.jsonPrimitive?.content
            assertTrue("工具名不能为空", !name.isNullOrBlank())
            val description = function["description"]?.jsonPrimitive?.content
            assertTrue("工具 $name 缺少说明", !description.isNullOrBlank())
            val parameters =
                function["parameters"]?.jsonObject
                    ?: error("工具 $name 缺少参数 schema")
            assertEquals("object", parameters["type"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun toolNames_areUnique() {
        val specs = buildToolSpecs(listOf(cabinet, log))
        val names =
            Json
                .parseToJsonElement(specs)
                .jsonArray
                .map {
                    it.jsonObject["function"]!!
                        .jsonObject["name"]!!
                        .jsonPrimitive.content
                }
        assertEquals(names.size, names.distinct().size)
    }

    @Test
    fun toolSpecs_areSortedByNameSoThePromptPrefixStaysStable() {
        // 清单顺序必须稳定：服务端对「每轮都一样的长前缀」有 prompt 缓存，
        // 顺序一飘前缀就失效，整段工具清单按未命中计费；
        // 而注册顺序会随 Hilt 注入顺序变化，所以拼装时必须自己排序。
        val aaa = FakeTool("aaa_tool", "甲", """{"type":"object","properties":{}}""")
        val zzz = FakeTool("zzz_tool", "乙", """{"type":"object","properties":{}}""")

        fun namesOf(specs: String): List<String> =
            Json.parseToJsonElement(specs).jsonArray.map { entry ->
                val function = entry.jsonObject["function"]!!.jsonObject
                function["name"]!!.jsonPrimitive.content
            }

        assertEquals(listOf("aaa_tool", "zzz_tool"), namesOf(buildToolSpecs(listOf(aaa, zzz))))
        assertEquals(
            "换个注册顺序必须拼出同一份清单",
            namesOf(buildToolSpecs(listOf(aaa, zzz))),
            namesOf(buildToolSpecs(listOf(zzz, aaa))),
        )
    }

    @Test
    fun malformedSchema_throwsInsteadOfSendingBrokenJson() {
        // 参数 schema 写错了的话，宁可**在这里炸**，
        // 也不要发出一份模型看不懂的清单 ——
        // 后者的表现是「模型就是不调工具」，极难排查。
        val broken = FakeTool("x", "说明", "{不是合法 JSON")
        val failed =
            runCatching { buildToolSpecs(listOf(broken)) }.isFailure
        assertTrue("非法的参数 schema 必须在拼装时就失败", failed)
    }
}
