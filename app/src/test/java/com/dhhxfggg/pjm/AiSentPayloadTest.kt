package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.sentPayloadObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具回执 → 附件的那条隐性契约。
 *
 * ### 它坏过一次，坏得非常安静
 * `ChatService.collectSentFiles` 以前写死 `envelope.payload as? JsonObject`，
 * 而工具习惯返回 `textPayload(json.toString())` —— 一个**字符串**包着 JSON。
 * 类型转换失败 → 直接 `return` → 附件永远不落库。
 *
 * 表现：模型收到「已发送」的回执，回答里说「给你发了一张图」，
 * 用户那边什么都没有。日志没有异常、门禁全绿、单测也全过 ——
 * 因为没有任何测试盯着「payload 的形状」。
 *
 * 所以这里把两种形态都钉住：对象直接用；字符串能被解析；解析不了就当没有附件。
 */
class AiSentPayloadTest {
    @Test
    fun jsonObjectPayloadIsUsedAsIs() {
        val obj =
            buildJsonObject {
                put("sent", "images/a.jpg")
                put("name", "a.jpg")
            }
        assertEquals(obj, sentPayloadObject(obj))
    }

    @Test
    fun stringWrappedJsonPayloadIsDecoded() {
        // 这是工具里最常见的写法：textPayload(json.toString())
        val raw = """{"sent":"images/b.jpg","name":"b.jpg","size":12}"""
        val obj = sentPayloadObject(JsonPrimitive(raw))
        assertTrue("字符串包着的 JSON 必须能解出来，否则附件静默丢失", obj != null)
        assertEquals("images/b.jpg", obj!!["sent"]?.let { (it as JsonPrimitive).content })
    }

    @Test
    fun nonObjectPayloadMeansNoAttachment() {
        assertNull("普通文本里没有附件信息", sentPayloadObject(JsonPrimitive("not json at all")))
        assertNull("数组也不是附件对象", sentPayloadObject(kotlinx.serialization.json.JsonArray(emptyList<JsonObject>())))
    }

    @Test
    fun chatServiceParsesPayloadThroughTheHelper() {
        // 这条守的是**调用点**：helper 存在但没人用，等于没修。
        // 曾经坏掉的那一行就是 `envelope.payload as? JsonObject` —— 字符串形态一律失效。
        // 附件收集已拆到 ChatAttachmentPreparer；ChatService 必须委托给它。
        val source = java.io.File("src/main/java/com/dhhxfggg/pjm/domain/ai/ChatAttachmentPreparer.kt").readText(Charsets.UTF_8)
        val service = java.io.File("src/main/java/com/dhhxfggg/pjm/domain/ai/ChatService.kt").readText(Charsets.UTF_8)
        assertTrue(
            "collectSentFiles 必须经 sentPayloadObject 解析回执，不能直接 as? JsonObject",
            !source.contains("envelope.payload as? JsonObject"),
        )
        assertTrue(
            "ChatAttachmentPreparer 里应当调用 sentPayloadObject",
            source.contains("sentPayloadObject("),
        )
        assertTrue(
            "ChatService 必须把工具回执交给 attachmentPreparer.collectSentFiles",
            service.contains("attachmentPreparer.collectSentFiles("),
        )
    }
}
