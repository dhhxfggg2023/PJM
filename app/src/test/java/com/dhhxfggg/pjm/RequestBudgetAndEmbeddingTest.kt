package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.embedding.parseVectors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 向量响应 index 校验。
 */
class RequestBudgetAndEmbeddingTest {
    private fun body(vararg items: Pair<Int, List<Double>>): String {
        val data =
            items.joinToString(",") { (index, vec) ->
                "{\"index\":$index,\"embedding\":[" + vec.joinToString(",") + "]}"
            }
        return "{\"data\":[$data]}"
    }

    @Test
    fun validOutOfOrderIndicesAreReordered() {
        val parsed = parseVectors(body(1 to listOf(2.0, 2.0), 0 to listOf(1.0, 1.0)))
        assertEquals(2, parsed?.size)
        assertEquals(1f, parsed!![0][0])
        assertEquals(2f, parsed[1][0])
    }

    @Test
    fun duplicateIndicesAreRejected() {
        assertNull(
            "index 重复会让向量与文本错位，必须整批判失败",
            parseVectors(body(0 to listOf(1.0, 1.0), 0 to listOf(2.0, 2.0))),
        )
    }

    @Test
    fun outOfRangeIndexIsRejected() {
        assertNull(parseVectors(body(0 to listOf(1.0, 1.0), 5 to listOf(2.0, 2.0))))
    }
}
