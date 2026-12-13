package com.dhhxfggg.pjm.domain.ai.embedding

import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeChunk
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeHit
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import kotlin.math.pow

/**
 * 用向量分数给记忆与知识块排序。
 *
 * 与 [com.dhhxfggg.pjm.domain.ai.memory.MemoryRetriever] 是两条并列的召回路径：
 * 一个靠字面重叠，一个靠语义相似。**不混合分数** —— 字面重叠是 0..1 的覆盖率，
 * 余弦是 -1..1 的夹角，两者没有共同刻度，混在一起排出来的顺序无法解释。
 *
 * 语义路径可用时整条走它；不可用（没开、没索引完、请求失败）时整条走字面。
 * 这个二选一由 [SemanticRetrieval] 决定，这里只做纯计算。
 */
object SemanticRanker {
    /**
     * 知识块的最低余弦。
     *
     * 不同模型的分布不一样，但中文文本里「相关」通常明显高于 0.3，
     * 而 0.2 左右大量是弱相关。低于阈值宁可不注入 —— 塞一段无关原文
     * 比不塞更糟：模型会认真地从里面找答案。
     */
    const val MIN_KNOWLEDGE_COSINE = 0.25

    /** 新近度半衰期：与字面召回保持一致 */
    private const val HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000

    private const val WEIGHT_RELEVANCE = 0.70
    private const val WEIGHT_IMPORTANCE = 0.15
    private const val WEIGHT_RECENCY = 0.15
    private const val PINNED_BONUS = 0.15

    /**
     * 记忆排序。
     *
     * @param scoreText 文本 → 余弦（null = 没算过）。调用方保证每条都有值。
     */
    fun rankMemory(
        entries: List<MemoryEntry>,
        scoreText: (String) -> Double?,
        limit: Int,
        now: Long,
    ): List<MemoryEntry> {
        if (limit <= 0) return emptyList()
        return entries
            .mapNotNull { entry ->
                val cosine = scoreText(entry.text) ?: return@mapNotNull null
                // 余弦映射到 0..1：负相关也是「有一点关系」，但远低于正相关
                val relevance = ((cosine + 1.0) / 2.0).coerceIn(0.0, 1.0)
                val importance = entry.importance.coerceIn(MemoryEntry.IMPORTANCE_RANGE) / 5.0
                val last = if (entry.lastUsedAt > 0) entry.lastUsedAt else entry.createdAt
                val recency = 0.5.pow((now - last).coerceAtLeast(0L).toDouble() / HALF_LIFE_MS)
                val pinned = if (entry.pinned) PINNED_BONUS else 0.0
                entry to (WEIGHT_RELEVANCE * relevance + WEIGHT_IMPORTANCE * importance + WEIGHT_RECENCY * recency + pinned)
            }.sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /**
     * 知识块排序。
     *
     * 低于 [MIN_KNOWLEDGE_COSINE] 的直接不出现；再按 token 预算截断。
     * 预算与字面路径共用 [ContextManager.estimateTokens]，两边的账才能对上。
     */
    fun rankKnowledge(
        chunks: List<KnowledgeChunk>,
        scoreText: (String) -> Double?,
        limit: Int,
        maxTokens: Int,
    ): List<KnowledgeHit> {
        if (limit <= 0) return emptyList()
        val scored =
            chunks
                .mapNotNull { chunk ->
                    val cosine = scoreText(chunk.text) ?: return@mapNotNull null
                    if (cosine < MIN_KNOWLEDGE_COSINE) return@mapNotNull null
                    KnowledgeHit(docId = chunk.docId, title = chunk.title, text = chunk.text, score = cosine)
                }.sortedByDescending { it.score }
        val kept = mutableListOf<KnowledgeHit>()
        var used = 0
        for (hit in scored) {
            if (kept.size >= limit) break
            val cost = ContextManager.estimateTokens(hit.text)
            if (used + cost > maxTokens) continue
            kept.add(hit)
            used += cost
        }
        return kept
    }
}
