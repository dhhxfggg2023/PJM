package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeChunker
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeCodec
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeDoc
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeHit
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgePrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 知识库的核心行为：切块、编解码、注入上限。
 *
 * 检索本身依赖 Context/DataStore，放在设备上验；这里守住"能切、能存、能读、不超预算"。
 */
class KnowledgeTest {
    @Test
    fun shortTextStaysOneChunk() {
        val chunks = KnowledgeChunker.split("一句话的资料")
        assertEquals(1, chunks.size)
        assertEquals("一句话的资料", chunks.single())
    }

    @Test
    fun longTextSplitsIntoBoundedChunks() {
        val text = "这是一段很长的资料，".repeat(200)
        val chunks = KnowledgeChunker.split(text)
        assertTrue(chunks.size >= 3)
        chunks.forEach { chunk ->
            assertTrue("chunk too big: " + chunk.length, chunk.length <= KnowledgeChunker.TARGET_CHARS + KnowledgeChunker.OVERLAP_CHARS + 10)
        }
    }

    @Test
    fun codecRoundTrips() {
        val docs =
            listOf(
                KnowledgeDoc(id = "d1", title = "书一", charCount = 1200, chunkCount = 3, createdAt = 5L),
                KnowledgeDoc(id = "d2", title = "书二", enabled = false),
            )
        val decoded = KnowledgeCodec.decode(KnowledgeCodec.encode(docs))
        assertEquals(2, decoded.size)
        assertEquals("书一", decoded[0].title)
        assertEquals(3, decoded[0].chunkCount)
        assertTrue(!decoded[1].enabled)
    }

    @Test
    fun promptCarriesSourceAndStaysWithinBudget() {
        val hits =
            listOf(
                KnowledgeHit("d1", "PJM 手册", "第一段原文".repeat(60), 0.9),
                KnowledgeHit("d2", "另一本", "第二段原文".repeat(60), 0.8),
            )
        val block = KnowledgePrompt.render(hits, maxTokens = 700)
        assertNotNull(block)
        assertTrue(block!!.contains("PJM 手册"))
        assertTrue(ContextManager.estimateTokens(block) <= 700)
    }
}
