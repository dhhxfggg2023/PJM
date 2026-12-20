package com.dhhxfggg.pjm.domain.ai

/**
 * 把模型正文里的 `<think>…</think>` 思考段拆出来。
 *
 * 与界面层（ChatMessageItems.parseThinkTags）同一套规则，但这里是**落库前**的拆分：
 * 以前只在渲染时隐藏思考段，库里 `content` 仍是含 `<think>` 的整段原文，下一轮请求
 * 又把思考草稿当作正式回答回喂给模型。
 */
internal data class ThinkSplit(
    val reasoning: String?,
    val body: String,
)

internal fun splitThinkTags(content: String): ThinkSplit {
    if (!content.contains("<think>")) return ThinkSplit(null, content)
    val start = content.indexOf("<think>")
    val end = content.indexOf("</think>")
    return if (end > start) {
        val reasoning = content.substring(start + 7, end).trim()
        val body = (content.substring(0, start) + content.substring(end + 8)).trim()
        ThinkSplit(reasoning.takeIf { it.isNotEmpty() }, body)
    } else {
        val reasoning = content.substring(start + 7).trim()
        val body = content.substring(0, start).trim()
        ThinkSplit(reasoning.takeIf { it.isNotEmpty() }, body)
    }
}
