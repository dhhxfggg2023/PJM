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
    fun payloadWithoutArrayIsLeftAlone() {
        val payload =
            buildJsonObject {
                put("files", JsonPrimitive("没有数组的结构"))
                put("note", JsonPrimitive("不该被改"))
            }
        assertEquals(payload.toString(), ToolOutputLimit.clipPayload(payload).toString())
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
