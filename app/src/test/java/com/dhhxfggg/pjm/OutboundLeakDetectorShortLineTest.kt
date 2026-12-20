package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.OutboundLeakDetector
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 出站审查的短行 / 非字符串叶子保护。
 *
 * 旧实现把归一化后短于 24 字符的字段整条丢弃，多行短日志因此完全不受保护；
 * 数字/布尔与对象键名也不在保护集合里。
 */
class OutboundLeakDetectorShortLineTest {
    private val shortLine = "E/TAG: fail-9f3a"

    @Test
    fun shortLogLineIsProtectedAndBlockedWhenSentAsQuery() {
        val payload =
            buildJsonObject {
                put(
                    "lines",
                    buildJsonArray {
                        add(JsonPrimitive("info: ok"))
                        add(JsonPrimitive(shortLine))
                    },
                )
            }
        val protected = OutboundLeakDetector.protectedTexts(payload)
        assertTrue("短行应进入保护集合: $protected", protected.contains(OutboundLeakDetector.normalize(shortLine)))
        assertTrue(
            "把短日志行拼进检索词必须被拦住",
            OutboundLeakDetector.containsProtected("查一下 $shortLine 是什么错误", protected),
        )
        assertFalse("普通检索词不得误伤", OutboundLeakDetector.containsProtected("今天北京天气怎么样", protected))
    }

    @Test
    fun nonStringLeavesAndObjectKeysAreCollected() {
        val payload =
            buildJsonObject {
                put("count", JsonPrimitive(110101199001011234L))
                put("flag", JsonPrimitive(true))
                put("confidential-key-abc", JsonPrimitive(""))
            }
        val collected = OutboundLeakDetector.collectStrings(payload)
        assertTrue("数字叶子必须收集", collected.any { it.contains("110101199001011234") })
        assertTrue("布尔叶子必须收集", collected.contains("true"))
        assertTrue("对象键名必须收集", collected.contains("confidential-key-abc"))
    }
}
