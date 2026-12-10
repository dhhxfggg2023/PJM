package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ToolOutputLimit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具输出裁剪的测试。
 *
 * 这一组测试守的是一个**实机复现过的故障**：
 * 上一版把结构化载荷 `payload.toString()` 之后按字符数切一刀，
 * 结果模型收到的是语法不合法的半截 JSON + 一层多余的转义。
 * 实测表现是模型整段放弃，回答「我无法查看日志」——
 * 而工具其实跑成功了。用户看到的是 AI 明明能查却说查不到。
 */
class ToolOutputLimitTest {
    /** 构造一个带长数组的结构化载荷（模拟日志行 / 文件清单） */
    private fun payloadWithLines(count: Int) =
        buildJsonObject {
            put("matchedLines", JsonPrimitive(count))
            put(
                "lines",
                buildJsonArray {
                    repeat(count) { i ->
                        add(JsonPrimitive("[2026-12-05 00:00:00.000] [I] [main] 第 $i 行日志内容，长度凑一点"))
                    }
                },
            )
        }

    @Test
    fun smallPayloadIsReturnedUnchanged() {
        val payload = payloadWithLines(3)
        val clipped = ToolOutputLimit.clipPayload(payload)
        assertEquals(payload.toString(), clipped.toString())
    }

    @Test
    fun clippedPayloadIsStillValidJson() {
        val clipped = ToolOutputLimit.clipPayload(payloadWithLines(400))
        // 合法 JSON 的基本要求：能被解析回来，且不是字符串包着 JSON
        val parsed = Json.parseToJsonElement(clipped.toString())
        assertNotNull(parsed)
        assertTrue("裁剪后应当是对象，而不是被二次编码的字符串", parsed is kotlinx.serialization.json.JsonObject)
    }

    @Test
    fun clippedPayloadFitsWithinLimit() {
        val clipped = ToolOutputLimit.clipPayload(payloadWithLines(400))
        assertTrue(
            "裁剪后长度 ${clipped.toString().length} 应不超过上限",
            clipped.toString().length <= ToolOutputLimit.MAX_CHARS,
        )
    }

    @Test
    fun clippedPayloadSaysHowMuchWasDropped() {
        val original = payloadWithLines(400)
        val clipped = ToolOutputLimit.clipPayload(original).jsonObject
        val kept = clipped["lines"]?.jsonArray?.size ?: 0
        val total = original.jsonObject["lines"]?.jsonArray?.size ?: 0
        assertTrue("必须真的删掉了一些行", kept < total)
        assertTrue("必须标记 truncated", clipped["truncated"]?.jsonPrimitive?.content == "true")
        assertEquals(
            "notShown 必须等于被删掉的行数",
            total - kept,
            clipped["notShown"]?.jsonPrimitive?.content?.toInt(),
        )
    }

    @Test
    fun otherFieldsSurviveClipping() {
        val clipped = ToolOutputLimit.clipPayload(payloadWithLines(400)).jsonObject
        // 裁剪只动那个大数组，其余字段必须原样保留 ——
        // 否则模型会丢掉「一共有多少行」这个关键信息。
        assertEquals("400", clipped["matchedLines"]?.jsonPrimitive?.content)
    }

    @Test
    fun smallPayloadWithoutArrayIsLeftAlone() {
        // 小载荷且没有数组：不该被改（也没有超限的必要）
        val payload =
            buildJsonObject {
                put("files", JsonPrimitive("没有数组的结构"))
                put("note", JsonPrimitive("不该被改"))
            }
        assertEquals(payload.toString(), ToolOutputLimit.clipPayload(payload).toString())
    }

    @Test
    fun oversizedPayloadWithoutArrayIsClipped() {
        // ### 为什么这条重要
        // 读文件工具的载荷是「全是标量」的形状：{name, path, totalChars, truncated, content}。
        // 旧实现只裁数组，遇到没有数组的载荷就直接放回原样 ——
        // 于是 `content` 能带 20000 字符进上下文，而上限形同虚设。
        // 这是上下文预算上最大的单块，且内容是**用户文件原文**。
        val payload =
            buildJsonObject {
                put("name", JsonPrimitive("a.txt"))
                put("path", JsonPrimitive("texts/a.txt"))
                put("totalChars", JsonPrimitive(20000))
                put("truncated", JsonPrimitive(false))
                put("content", JsonPrimitive("x".repeat(20000)))
            }
        val clipped = ToolOutputLimit.clipPayload(payload)
        assertTrue(
            "没有数组的超限载荷也必须被裁到上限内，实际 ${clipped.toString().length}",
            clipped.toString().length <= ToolOutputLimit.MAX_CHARS,
        )
        assertTrue(
            "必须标记 truncated",
            clipped.jsonObject["truncated"]?.jsonPrimitive?.content == "true",
        )
        assertNotNull(clipped.jsonObject["notShown"])
    }

    @Test
    fun clippingWithoutArrayKeepsOtherFields() {
        // 裁剪只动那个长字符串，其余字段必须原样保留 ——
        // 模型要靠 name / path 知道读的是哪个文件。
        val payload =
            buildJsonObject {
                put("name", JsonPrimitive("a.txt"))
                put("path", JsonPrimitive("texts/a.txt"))
                put("content", JsonPrimitive("x".repeat(20000)))
            }
        val clipped = ToolOutputLimit.clipPayload(payload).jsonObject
        assertEquals("a.txt", clipped["name"]?.jsonPrimitive?.content)
        assertEquals("texts/a.txt", clipped["path"]?.jsonPrimitive?.content)
    }

    @Test
    fun textClipStillAppendsTruncationNotice() {
        // 纯文本工具的裁剪路径不变：它本来就是一段自由文本，切一刀是对的
        val clipped = ToolOutputLimit.clip("x".repeat(ToolOutputLimit.MAX_CHARS + 100))
        assertTrue(clipped.length > ToolOutputLimit.MAX_CHARS)
        assertTrue(clipped.endsWith(ToolOutputLimit.TRUNCATION_NOTICE))
    }

    @Test
    fun arrayIsActuallyTrimmedNotAllRemoved() {
        // 大上限时应该一条都不删
        val payload = payloadWithLines(10)
        val clipped = ToolOutputLimit.clipPayload(payload, maxChars = 10_000).jsonObject
        assertEquals(10, (clipped["lines"] as JsonArray).size)
    }
}
