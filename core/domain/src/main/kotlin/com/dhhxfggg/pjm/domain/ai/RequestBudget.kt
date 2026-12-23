package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.ai.ContextManager.estimateTokens

/**
 * 请求大小的最后一道闸门。
 *
 * ### 为什么需要它
 * 真正把请求撑到几十万 token 的，从来不是用户打的字，而是**装配逻辑的 bug**：
 * 摘要随历史线性增长、检索把整本书回灌、工具结果没限长、某次重构把边界弄丢。
 * 这些错误在正常路径上测不出来 —— 只有线上某次对话突然 400、账单暴涨才暴露。
 *
 * [ContextManager] 管的是「按窗口预算裁剪」，那是**策略**；
 * 这里是「无论如何都不能超过这个数」，是**底线**。
 * 两者都不该是对方的前提条件。
 *
 * ### 超了怎么办
 * 按**整轮**从最旧端丢（与 [ContextManager.pack] 同一套单位），
 * 因为拆开一轮会留下孤儿工具消息，部分 API 直接 400。
 * 只剩最后一轮仍然超限时，只保留最后一条用户消息 —— 这一轮的问题不能丢。
 *
 * 这一层不做日志之外的任何「智能」：不调模型、不压缩、不重排。
 * 它只保证一件事：**发出去的东西一定在硬上限以内**。
 */
object RequestBudget {
    /**
     * 绝对上限（token）。
     *
     * 取 20 万：覆盖目前常见的 128k / 200k 窗口；
     * 再大的模型（1M 级）也先按这个数截 —— 一次请求 20 万 token 已经是
     * 这个应用能承受的成本上限，多出来的部分该走检索而不是整段塞进请求。
     */
    const val ABSOLUTE_MAX_TOKENS = 200_000

    /** 每条消息在协议层的固定开销（role、分隔符、包裹），与 ChatService 的估算口径一致 */
    private const val MESSAGE_OVERHEAD_TOKENS = 4

    /** 用户消息角色标记，与 `ROLE_USER` 同一协议值（纯模块不反向依赖 ChatService）。 */
    private const val ROLE_USER = "user"

    /**
     * 这次请求的硬上限。
     *
     * 服务端声明了窗口就取窗口（但不超过 [ABSOLUTE_MAX_TOKENS]）；
     * 没声明就只用绝对上限 —— 不能拿一个猜出来的窗口去裁用户的历史。
     */
    fun hardLimit(contextWindow: Int?): Int {
        val window = contextWindow?.takeIf { it > 0 }
        return if (window == null) ABSOLUTE_MAX_TOKENS else minOf(window, ABSOLUTE_MAX_TOKENS)
    }

    /** 单段文本的 token 估算；null / 空串算 0 */
    fun estimateOf(text: String?): Int = if (text.isNullOrEmpty()) 0 else estimateTokens(text)

    /** 一批消息的 token 估算（含协议开销） */
    fun estimateHistory(history: List<AiMessage>): Int = history.sumOf { estimateTokens(it.content) + MESSAGE_OVERHEAD_TOKENS }

    /**
     * 把历史裁到硬上限以内。
     *
     * @param prompt system 提示词（含人格）
     * @param inputText 本轮随图一起发的正文；没有图时为 null
     * @param history 已装配好的历史（含摘要与本轮提问）
     * @param maxTokens [hardLimit] 的结果
     * @return 裁剪后的历史；**不会修改消息内容**，只整轮丢弃
     */
    fun trim(
        prompt: String,
        inputText: String?,
        history: List<AiMessage>,
        maxTokens: Int,
    ): List<AiMessage> {
        val fixed = estimateOf(prompt) + estimateOf(inputText)
        val historyBudget = maxTokens - fixed

        /** 兜底：只保留最后一条用户消息（没有用户消息时返回空）。绝不能把 assistant/tool 行当成「最后一条用户消息」。 */
        fun lastUserMessage(): List<AiMessage> = history.lastOrNull { it.role == ROLE_USER }?.let { listOf(it) } ?: emptyList()
        // system 自己就超了：没有可裁的东西，交给服务端报错比静默丢消息好
        if (historyBudget <= 0) return lastUserMessage()
        if (estimateHistory(history) <= historyBudget) return history

        val rounds = splitRounds(history)
        var start = 0
        while (start < rounds.size - 1 && estimateHistory(rounds.subList(start, rounds.size).flatten()) > historyBudget) {
            start++
        }
        val kept = rounds.subList(start, rounds.size).flatten()
        if (estimateHistory(kept) <= historyBudget) return kept
        // 最后一轮自己就超了（超长工具输出之类）：只留最后一条用户消息。
        // 用 lastOrNull { it.role == ROLE_USER } 而不是 lastOrNull()：本轮收尾请求的历史最后一条
        // 可能是 tool / assistant，旧写法会把非用户消息当「用户的问题」发出去。
        return lastUserMessage()
    }

    /** 按「用户消息开启新一轮」切分，与 [ContextManager.splitIntoRounds] 同口径 */
    private fun splitRounds(history: List<AiMessage>): List<List<AiMessage>> {
        val rounds = mutableListOf<List<AiMessage>>()
        var current = mutableListOf<AiMessage>()
        for (item in history) {
            if (item.role == ROLE_USER && current.isNotEmpty()) {
                rounds.add(current)
                current = mutableListOf()
            }
            current.add(item)
        }
        if (current.isNotEmpty()) rounds.add(current)
        return rounds
    }
}
