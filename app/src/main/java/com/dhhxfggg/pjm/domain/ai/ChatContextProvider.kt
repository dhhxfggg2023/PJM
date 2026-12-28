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

    /**
     * 把动态注入块（语气、记忆/知识检索、重复调用提醒）追加到**本轮用户消息的尾部**。
     *
     * ### 为什么不再插到本轮问题之前
     * 以前注入块是独立的 user 消息，插在「本轮提问」前面。对多轮对话来说，
     * 这个位置落在上一轮回答之后、下一轮请求的中间：上一轮请求的历史是
     * `[u1, a1, u2]`，这一轮变成 `[u1, a1, 注入块, u2, a2, 注入块, u3]` ——
     * 从 `u1` 之后第一个 token 起就与上一轮不同，服务商的前缀缓存（按请求开头
     * 连续相同 token 命中）每一轮都全部失效，历史越长浪费越大。
     *
     * 追加到本轮用户消息尾部后，前 N-1 轮历史与上一轮请求**逐字节相同**，
     * 动态内容只出现在请求最末尾；而且它仍是同一条消息的一部分，不会多出一个
     * 「新一轮提问」把 [RequestBudget] 的轮次切分和「最后一条用户消息」兜底带偏。
     *
     * 没有任何可用块时原样返回（不复制列表）。
     */
    fun inject(
        messages: List<AiMessage>,
        blocks: List<String>,
    ): List<AiMessage> = injectInto(messages, blocks)

    companion object {
        private const val TAG = "ChatContextProvider"

        /** 注入块与正文、以及各块之间的分隔符 */
        const val BLOCK_SEPARATOR = "\n\n"

        /**
         * 纯函数形式的动态块注入：把合并后的后缀追加到最后一条 user 消息尾部。
         *
         * 与 [inject] 同一实现；抽到伴生对象是为了请求装配可以在不构造 DataStore 协作者的情况下做纯 JVM 回归。
         */
        fun injectInto(
            messages: List<AiMessage>,
            blocks: List<String>,
        ): List<AiMessage> {
            val suffix = mergedBlockText(blocks) ?: return messages
            val index = messages.indexOfLast { it.role == AiTurn.ROLE_USER }
            // 没有任何用户消息（理论上不会发生）：只能单独补一条，至少不丢上下文。
            if (index < 0) return messages + AiMessage(role = AiTurn.ROLE_USER, content = suffix)
            return messages.toMutableList().apply {
                val anchor = this[index]
                this[index] = anchor.copy(content = anchor.content + BLOCK_SEPARATOR + suffix)
            }
        }

        /**
         * 把一组注入块拼成一段后缀；没有可用块时返回 null。
         *
         * 装配器对 `inputText`（有图时随图发出的正文）也要拼同一段后缀，
         * 这样 `RemoteAiProvider` 才能凭内容相等认出 history 里本轮提问的副本并去重。
         */
        fun mergedBlockText(blocks: List<String>): String? = blocks.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.joinToString(BLOCK_SEPARATOR)
    }
}
