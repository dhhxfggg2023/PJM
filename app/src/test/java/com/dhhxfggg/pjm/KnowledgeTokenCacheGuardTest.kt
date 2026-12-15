package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 检索热路径守卫：切块文本与词集必须一起缓存，不能在每次 retrieve 时现算。 */
class KnowledgeTokenCacheGuardTest {
    private val source by lazy {
        File("src/main/java/com/dhhxfggg/pjm/domain/ai/knowledge/KnowledgeStore.kt").readText(Charsets.UTF_8)
    }

    @Test
    fun chunkCacheStoresTokenSets() {
        assertTrue(source.contains("private data class CachedChunks"))
        assertTrue(source.contains("val tokenSets: List<Set<String>>"))
        assertTrue(source.contains("chunkCache.getOrPut(doc.id)"))
        assertTrue(source.contains("CachedChunks.from(chunks)"))
    }

    @Test
    fun scoringUsesCachedTokenSets() {
        val scoredChunks = source.substringAfter("private fun scoredChunks").substringBefore("companion object")
        assertTrue(scoredChunks.contains("cached.tokenSets[index]"))
        assertTrue(!scoredChunks.contains("SearchTokens.of(chunk)"))
    }
}
