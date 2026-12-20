package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.ai.embedding.SemanticRetrieval
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgePrompt
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryPrompt
import com.dhhxfggg.pjm.domain.ai.memory.MemoryRetriever
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore

/**
 * 长期记忆与知识库的请求注入块。
 *
 * 从 ChatService 抽出来后，「读哪些库、按什么顺序插进历史」有了独立的所有者；
 * 请求装配只负责决定输入，不再同时承担检索策略。
 */
internal class ChatContextProvider(
    private val memoryStore: MemoryStore,
    private val knowledgeStore: KnowledgeStore,
    private val semanticRetrieval: SemanticRetrieval,
) {
    /** 记忆/知识总开关关着时返回空列表，连库都不读。 */
    suspend fun blocks(question: String?): List<String> {
        val settings = memoryStore.loadSettings()
        if (!settings.masterEnabled) return emptyList()
        val blocks = mutableListOf<String>()
        if (settings.memoryEnabled) {
            val book = memoryStore.load()
            val now = System.currentTimeMillis()
            // 语义可用时整条走语义；否则整条回退字面；两种分数不混排。
            val semantic = semanticRetrieval.rankMemory(book, question.orEmpty(), MemoryPrompt.MAX_RECALL, now)
            val picked =
                if (semantic != null) {
                    semantic
                } else {
                    MemoryRetriever.select(book, question.orEmpty(), MemoryPrompt.MAX_RECALL, now)
                }
            val rendered = MemoryPrompt.renderSelecting(book.profile, picked)
            rendered.block?.let { blocks.add(it) }
            // 只有真正进了注入块的记忆才算「被想起」：回写使用次数/最近使用时间，
            // 让新近度加权与「已使用」筛选/排序有数据可用。失败不影响聊天主流程。
            if (rendered.keptIds.isNotEmpty()) {
                runCatching { memoryStore.recordUsage(rendered.keptIds, now) }
                    .onFailure {
                        com.dhhxfggg.pjm.domain.util.PjmLogger
                            .w(TAG, "记录记忆使用失败", it as? Exception)
                    }
            }
        }
        if (settings.knowledgeEnabled && !question.isNullOrBlank()) {
            val hits =
                semanticRetrieval.knowledgeHits(
                    cue = question,
                    limit = KnowledgeStore.DEFAULT_LIMIT,
                    maxTokens = KnowledgeStore.DEFAULT_TOKEN_BUDGET,
                ) ?: knowledgeStore.retrieve(question)
            KnowledgePrompt.render(hits)?.let { blocks.add(it) }
        }
        return blocks
    }

    private companion object {
        const val TAG = "ChatContextProvider"
    }

    /** 把注入块插到本轮问题之前；有图时问题不在 history 里，只能追加到最后。 */
    fun inject(
        messages: List<AiMessage>,
        blocks: List<String>,
        questionInHistory: Boolean,
    ): List<AiMessage> {
        val usable = blocks.filter { it.isNotBlank() }
        if (usable.isEmpty()) return messages
        val extras = usable.map { AiMessage(role = AiTurn.ROLE_USER, content = it) }
        if (!questionInHistory) return messages + extras
        val index = messages.indexOfLast { it.role == AiTurn.ROLE_USER }
        if (index < 0) return messages + extras
        return messages.toMutableList().apply { addAll(index, extras) }
    }
}
