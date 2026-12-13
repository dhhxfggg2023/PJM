package com.dhhxfggg.pjm

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingClient
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingIndex
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingSettingsStore
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticRetrieval
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore

/**
 * 测试用：组一份「语义检索默认关」的实例。
 *
 * ChatService 的构造参数里有它，但这些测试不测语义；开关默认关，
 * 第一次调用会在读配置后立刻返回 null，不会加载索引、也不会发请求。
 * 收口在这里，免得四个测试文件各写一遍相同的五层依赖。
 */
fun semanticRetrievalForTest(context: Context): SemanticRetrieval =
    SemanticRetrieval(
        settingsStore = EmbeddingSettingsStore(context),
        client = EmbeddingClient(context, AiProviderStore(context)),
        index = EmbeddingIndex(context),
        knowledgeStore = KnowledgeStore(context),
        memoryStore = MemoryStore(context),
    )
