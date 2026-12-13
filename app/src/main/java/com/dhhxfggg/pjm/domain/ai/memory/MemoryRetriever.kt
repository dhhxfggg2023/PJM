package com.dhhxfggg.pjm.domain.ai.memory

import kotlin.math.pow

/**
 * 记忆召回打分：**纯本地、无 embedding**。
 *
 * 分数 = 词面相关 × 0.55 + 重要度 × 0.25 + 新近度 × 0.20 + 置顶加成。
 * 三项各自归一化后再加权，避免「某个维度数值大就主导排序」。
 *
 * ### 为什么不用向量
 * 手机上跑不了本机模型，调 API embedding 又要联网、要钱、要额外配置；
 * 而个人记忆的量级（几百条短句）用中文 bigram 重叠已经够用。
 * 真需要语义召回时，[MemoryRetriever] 是唯一替换点。
 */
object MemoryRetriever {
    /** 新近度半衰期：30 天没被用过，权重减半 */
    private const val HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000

    private const val WEIGHT_RELEVANCE = 0.55
    private const val WEIGHT_IMPORTANCE = 0.25
    private const val WEIGHT_RECENCY = 0.20
    private const val PINNED_BONUS = 0.30

    /** 切词：与知识库共用 [com.dhhxfggg.pjm.domain.ai.SearchTokens] */
    fun tokenize(text: String): Set<String> =
        com.dhhxfggg.pjm.domain.ai.SearchTokens
            .of(text)

    /** 单条记忆的分数；越大越该被想起 */
    fun score(
        entry: MemoryEntry,
        cueTokens: Set<String>,
        now: Long,
    ): Double {
        val entryTokens = tokenize(entry.text)
        val relevance =
            com.dhhxfggg.pjm.domain.ai.SearchTokens
                .overlap(cueTokens, entryTokens)
        val importance = entry.importance.coerceIn(MemoryEntry.IMPORTANCE_RANGE) / 5.0
        val last = if (entry.lastUsedAt > 0) entry.lastUsedAt else entry.createdAt
        val ageMs = (now - last).coerceAtLeast(0L)
        val recency = 0.5.pow(ageMs.toDouble() / HALF_LIFE_MS)
        val pinned = if (entry.pinned) PINNED_BONUS else 0.0
        return WEIGHT_RELEVANCE * relevance + WEIGHT_IMPORTANCE * importance + WEIGHT_RECENCY * recency + pinned
    }

    /**
     * 取前 [limit] 条。
     *
     * 线索为空（新会话第一句）时按「置顶 → 重要度 → 新近度」排，
     * 这时不需要相关性 —— 没有线索就没有"相关"可言。
     */
    fun select(
        book: MemoryBook,
        cue: String,
        limit: Int,
        now: Long,
    ): List<MemoryEntry> {
        if (limit <= 0 || book.entries.isEmpty()) return emptyList()
        val cueTokens = tokenize(cue)
        return book.entries
            .sortedWith(
                compareByDescending<MemoryEntry> { score(it, cueTokens, now) }
                    .thenByDescending { it.importance }
                    .thenByDescending { it.lastUsedAt },
            ).take(limit)
    }
}
