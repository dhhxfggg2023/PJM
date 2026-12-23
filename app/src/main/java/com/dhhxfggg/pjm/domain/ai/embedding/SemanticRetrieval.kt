package com.dhhxfggg.pjm.domain.ai.embedding

import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeHit
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** 索引进度；[total] 为 0 表示当前没有可索引的内容 */
data class SemanticStatus(
    val ready: Boolean,
    val indexed: Int,
    val total: Int,
) {
    /** 全部索引完才能整条走语义；否则整条回退字面检索 */
    val complete: Boolean
        get() = ready && indexed >= total

    /** 内容本身超过索引上限；这时无论点多少次都建不完 */
    val tooLarge: Boolean
        get() = total > EmbeddingIndex.MAX_ENTRIES
}

sealed interface SemanticBuildResult {
    data class Success(
        val added: Int,
        val total: Int,
    ) : SemanticBuildResult

    data class Failure(
        val reason: SemanticFailure,
    ) : SemanticBuildResult

    /** 待索引段落超过上限；不适合当普通失败提示（用户需要先删资料） */
    data class TooLarge(
        val total: Int,
        val max: Int,
    ) : SemanticBuildResult
}

/**
 * 语义召回的入口：配置、向量客户端、缓存、知识库与记忆库在这里汇合。
 *
 * ### 什么时候用语义、什么时候用字面
 * 只有**索引完整**时才整条切到语义。理由是两套分数不可比：
 * 一半条目用余弦、另一半用字面覆盖率，排出来的顺序没有意义。
 * 索引不完整时（刚打开、刚导入资料、刚换模型）继续用字面检索，
 * 并在设置页写清「已索引 X / Y」。
 *
 * ### 每轮一次小请求
 * 问题本身也要算一次向量。这是额外的网络请求与延迟，所以：
 *  - 只有开关打开且模型选好才会发生；
 *  - 用 [CUE_TIMEOUT_MS] 封顶，超时就回退字面，不让聊天卡住；
 *  - 失败一律回退，不把异常抛给聊天主流程。
 */
@Singleton
class SemanticRetrieval
    @Inject
    constructor(
        private val settingsStore: EmbeddingSettingsStore,
        private val client: EmbeddingClient,
        private val index: EmbeddingIndex,
        private val knowledgeStore: KnowledgeStore,
        private val memoryStore: MemoryStore,
    ) {
        /**
         * 语义召回记忆；null = 这次不可用，调用方应回退字面。
         *
         * @return 非 null 时即使列表为空也表示「可用且确实没有」，
         *   调用方不要再回退（否则空库会被算成不可用）
         */
        suspend fun rankMemory(
            book: MemoryBook,
            cue: String,
            limit: Int,
            now: Long,
        ): List<MemoryEntry>? =
            withContext(Dispatchers.IO) {
                if (cue.isBlank()) return@withContext null
                val settings = settingsStore.load()
                if (!settings.ready) return@withContext null
                index.ensureModel(settings.key)
                val entries = book.entries
                if (entries.isEmpty()) return@withContext emptyList()
                if (entries.any { !index.contains(it.text) }) return@withContext null
                val vector = cueVector(settings, cue) ?: return@withContext null
                SemanticRanker.rankMemory(
                    entries = entries,
                    scoreText = { text -> index.cosine(text, vector) },
                    limit = limit,
                    now = now,
                )
            }

        /** 语义召回知识块；null = 不可用，调用方回退 [KnowledgeStore.retrieve] */
        suspend fun knowledgeHits(
            cue: String,
            limit: Int,
            maxTokens: Int,
        ): List<KnowledgeHit>? =
            withContext(Dispatchers.IO) {
                if (cue.isBlank()) return@withContext null
                val settings = settingsStore.load()
                if (!settings.ready) return@withContext null
                index.ensureModel(settings.key)
                val chunks = knowledgeStore.allChunks()
                if (chunks.isEmpty()) return@withContext emptyList()
                if (chunks.any { !index.contains(it.text) }) return@withContext null
                val vector = cueVector(settings, cue) ?: return@withContext null
                SemanticRanker.rankKnowledge(
                    chunks = chunks,
                    scoreText = { text -> index.cosine(text, vector) },
                    limit = limit,
                    maxTokens = maxTokens,
                )
            }

        /** 设置页显示的进度 */
        suspend fun status(): SemanticStatus =
            withContext(Dispatchers.IO) {
                val settings = settingsStore.load()
                val book = memoryStore.load()
                val chunks = knowledgeStore.allChunks()
                if (!settings.ready) {
                    return@withContext SemanticStatus(
                        ready = false,
                        indexed = 0,
                        total = book.entries.size + chunks.size,
                    )
                }
                index.ensureModel(settings.key)
                val total = book.entries.size + chunks.size
                val indexed =
                    book.entries.count { index.contains(it.text) } +
                        chunks.count { index.contains(it.text) }
                SemanticStatus(ready = true, indexed = indexed, total = total)
            }

        /**
         * 建立/补齐索引。
         *
         * ### 只算缺的
         * 每批开始前先与缓存比对，已有的跳过。所以「导入一份新资料」之后再点，
         * 只为新资料付钱，不会把整个库重算一遍。
         *
         * ### 每 8 批落一次盘
         * 每批都写几 MB 的索引文件，几百批会把闪存写穿；
         * 而完全不落盘的话，中途被杀就白算了。8 批是一个折中。
         */
        suspend fun build(
            onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        ): SemanticBuildResult =
            withContext(Dispatchers.IO) {
                val settings = settingsStore.load()
                if (!settings.ready) return@withContext SemanticBuildResult.Failure(SemanticFailure.NotConfigured)
                index.ensureModel(settings.key)

                val book = memoryStore.load()
                val chunks = knowledgeStore.allChunks()
                val texts = LinkedHashSet<String>()
                book.entries.forEach { texts.add(it.text) }
                chunks.forEach { texts.add(it.text) }
                val total = texts.size
                if (total > EmbeddingIndex.MAX_ENTRIES) {
                    return@withContext SemanticBuildResult.TooLarge(total, EmbeddingIndex.MAX_ENTRIES)
                }
                val missing = texts.filterNot { index.contains(it) }
                if (missing.isEmpty()) {
                    onProgress(total, total)
                    return@withContext SemanticBuildResult.Success(added = 0, total = total)
                }

                var done = 0
                val alreadyIndexed = total - missing.size
                missing.chunked(BATCH_SIZE).forEachIndexed { batchIndex, batch ->
                    val outcome = client.embed(settings.baseUrl, settings.modelId, batch)
                    when (outcome) {
                        is EmbeddingOutcome.Failure -> {
                            index.save()
                            return@withContext SemanticBuildResult.Failure(SemanticFailure.Embed(outcome.reason))
                        }
                        is EmbeddingOutcome.Success -> {
                            if (outcome.vectors.size != batch.size) {
                                index.save()
                                return@withContext SemanticBuildResult.Failure(SemanticFailure.VectorCountMismatch)
                            }
                            outcome.vectors.forEachIndexed { position, vector -> index.put(batch[position], vector) }
                            done += batch.size
                            onProgress(alreadyIndexed + done, total)
                            if (batchIndex % SAVE_EVERY_BATCHES == 0) index.save()
                        }
                    }
                }
                index.save()
                SemanticBuildResult.Success(added = missing.size, total = total)
            }

        /** 问题向量；超时或失败返回 null，调用方回退 */
        private suspend fun cueVector(
            settings: EmbeddingSettings,
            cue: String,
        ): FloatArray? =
            withTimeoutOrNull(CUE_TIMEOUT_MS) {
                when (val outcome = client.embed(settings.baseUrl, settings.modelId, listOf(cue))) {
                    is EmbeddingOutcome.Failure -> null
                    is EmbeddingOutcome.Success -> outcome.vectors.firstOrNull()
                }
            }

        private companion object {
            /** 问题向量的等待上限；超过就回退字面，不能让聊天卡在装配阶段 */
            const val CUE_TIMEOUT_MS = 2_500L

            /** 与 [EmbeddingClient] 的批次一致 */
            const val BATCH_SIZE = 16

            const val SAVE_EVERY_BATCHES = 8
        }
    }
