package com.dhhxfggg.pjm.domain.ai.knowledge

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.ai.SearchTokens
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private val Context.aiKnowledgeDataStore by contextScopedDataStore(
    name = "ai_knowledge",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 知识库：原文存文件，元数据存 DataStore，检索靠本地词法（中文 bigram）。
 *
 * ### 为什么原文不塞进 DataStore
 * DataStore 每次写会重写整个文件；一本书动辄几百 KB，混在偏好里会让每次
 * 开关都变慢。原文放独立文件、元数据只留几十字节，写放大就固定了。
 *
 * ### 为什么切块不落库
 * 切块是**派生数据**：改了切块策略就应该能一键重建，而不是迁移一张表。
 * 只有几十个文档时，读文件 + 切块在毫秒级；chunk 用 id 缓存，
 * 同一份文档在进程内只切一次。
 *
 * ### v1 的边界
 * 还没有向量检索、没有跨设备知识包。检索只按词面重叠，
 * 换成 embedding 时只需替换 [retrieve]。
 */
@Singleton
class KnowledgeStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiKnowledgeDataStore

        private val chunkCache = ConcurrentHashMap<String, List<String>>()

        val docs: Flow<List<KnowledgeDoc>> = dataStore.data.map { prefs -> KnowledgeCodec.decode(prefs[KEY_DOCS]) }

        suspend fun load(): List<KnowledgeDoc> = docs.first()

        private fun dir(): File = File(context.filesDir, "knowledge").apply { mkdirs() }

        /** 导入一段文本；切不出块时返回 null（不产生空文档） */
        suspend fun addDocument(
            title: String,
            text: String,
            now: Long = System.currentTimeMillis(),
        ): KnowledgeDoc? =
            withContext(Dispatchers.IO) {
                val body = text.trim()
                if (body.isEmpty()) return@withContext null
                val chunks = KnowledgeChunker.split(body)
                if (chunks.isEmpty()) return@withContext null
                val id = UUID.randomUUID().toString()
                File(dir(), id + ".txt").writeText(body, Charsets.UTF_8)
                val doc =
                    KnowledgeDoc(
                        id = id,
                        title = title.trim().ifBlank { context.getString(com.dhhxfggg.pjm.R.string.ai_knowledge_untitled) },
                        charCount = body.length,
                        chunkCount = chunks.size,
                        createdAt = now,
                    )
                dataStore.edit { prefs ->
                    val list = KnowledgeCodec.decode(prefs[KEY_DOCS])
                    prefs[KEY_DOCS] = KnowledgeCodec.encode((listOf(doc) + list).take(MAX_DOCS))
                }
                chunkCache[id] = chunks
                doc
            }

        suspend fun delete(id: String) =
            withContext(Dispatchers.IO) {
                File(dir(), id + ".txt").delete()
                chunkCache.remove(id)
                dataStore.edit { prefs ->
                    prefs[KEY_DOCS] = KnowledgeCodec.encode(KnowledgeCodec.decode(prefs[KEY_DOCS]).filterNot { it.id == id })
                }
            }

        suspend fun setEnabled(
            id: String,
            enabled: Boolean,
        ) {
            dataStore.edit { prefs ->
                val docs = KnowledgeCodec.decode(prefs[KEY_DOCS]).map { if (it.id == id) it.copy(enabled = enabled) else it }
                prefs[KEY_DOCS] = KnowledgeCodec.encode(docs)
            }
        }

        /**
         * 检索最相关的几块原文。
         *
         * @param cue 用户这一轮的问题
         * @param maxTokens 注入预算；按块累加，超了就丢后面的
         */
        suspend fun retrieve(
            cue: String,
            limit: Int = DEFAULT_LIMIT,
            maxTokens: Int = DEFAULT_TOKEN_BUDGET,
        ): List<KnowledgeHit> =
            withContext(Dispatchers.IO) {
                val cueTokens = SearchTokens.of(cue)
                if (cueTokens.isEmpty()) return@withContext emptyList()
                val hits =
                    load()
                        .asSequence()
                        .filter { it.enabled }
                        .mapNotNull { doc -> bestHit(doc, cueTokens) }
                        .sortedByDescending { it.score }
                        .take(limit)
                        .toList()
                val kept = mutableListOf<KnowledgeHit>()
                var used = 0
                hits.forEach { hit ->
                    val cost = ContextManager.estimateTokens(hit.text)
                    if (used + cost > maxTokens) return@forEach
                    kept.add(hit)
                    used += cost
                }
                kept
            }

        private fun bestHit(
            doc: KnowledgeDoc,
            cueTokens: Set<String>,
        ): KnowledgeHit? {
            val chunks =
                chunkCache.getOrPut(doc.id) {
                    File(dir(), doc.id + ".txt")
                        .takeIf { it.isFile }
                        ?.readText(Charsets.UTF_8)
                        ?.let { KnowledgeChunker.split(it) }
                        .orEmpty()
                }
            if (chunks.isEmpty()) return null
            var best: String? = null
            var bestScore = 0.0
            chunks.forEach { chunk ->
                val score = SearchTokens.overlap(cueTokens, SearchTokens.of(chunk))
                if (score > bestScore) {
                    bestScore = score
                    best = chunk
                }
            }
            val text = best ?: return null
            if (bestScore <= 0.0) return null
            return KnowledgeHit(docId = doc.id, title = doc.title, text = text, score = bestScore)
        }

        companion object {
            /** 文档上限：再多就该上真正的库了 */
            const val MAX_DOCS = 200

            const val DEFAULT_LIMIT = 3

            const val DEFAULT_TOKEN_BUDGET = 600

            private val KEY_DOCS = stringPreferencesKey("knowledge_docs")
        }
    }
