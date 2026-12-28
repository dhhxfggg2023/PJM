package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.RemoteRequestVariants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RemoteRequestVariants 的降级顺序与形状契约（纯 JVM，不需要 Context/网络）。 */
class RemoteRequestVariantsPureJvmTest {
    @Test
    fun ladderHasFiveVariantsInDegradingOrder() {
        val labels = RemoteRequestVariants.STREAM.map { it.label }
        assertEquals(listOf("full", "no-tools", "no-stream-options", "no-reasoning", "minimal-non-stream"), labels)
    }

    @Test
    fun eachStepDropsExactlyThePreviouslyRejectedCapability() {
        val variants = RemoteRequestVariants.STREAM
        assertTrue("第一档必须能力全开", variants[0].let { it.stream && it.withTools && it.withStreamOptions && it.withReasoning && it.withMaxTokens })
        // no-tools：只去掉工具，其余能力保留
        assertFalse(variants[1].withTools)
        assertTrue(variants[1].stream && variants[1].withStreamOptions && variants[1].withReasoning && variants[1].withMaxTokens)
        // no-stream-options：再去掉 stream_options
        assertFalse(variants[2].withTools || variants[2].withStreamOptions)
        assertTrue(variants[2].stream && variants[2].withReasoning && variants[2].withMaxTokens)
        // no-reasoning：再去掉思考强度
        assertFalse(variants[3].withTools || variants[3].withStreamOptions || variants[3].withReasoning)
        assertTrue(variants[3].stream && variants[3].withMaxTokens)
        // minimal-non-stream：只留 model + messages
        assertFalse(variants[4].stream || variants[4].withTools || variants[4].withStreamOptions || variants[4].withReasoning || variants[4].withMaxTokens)
    }

    @Test
    fun variantIsAValueTypeWithWorkingCopyAndEquality() {
        val first = RemoteRequestVariants.STREAM.first()
        val copied = first.copy(label = "custom")
        assertEquals("custom", copied.label)
        assertEquals(first.stream, copied.stream)
        assertNotEquals(first, copied)
        assertEquals(first, first.copy())
        assertEquals(first.hashCode(), first.copy().hashCode())
        assertTrue(first.toString().contains("full"))
    }
}
