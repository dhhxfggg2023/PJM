package com.dhhxfggg.pjm.domain.ai.mood

import com.dhhxfggg.pjm.domain.ai.ContextManager
import java.util.Locale

/**
 * 把「AI 判断的当前语气」渲染成一块注入。
 *
 * ### 措辞的三个要点
 * 1. **推断**，不是事实。写「判断」而不写「用户就是」——模型不该把自己的猜测
 *    当成用户确认过的状态继续发挥。
 * 2. **不要点破**。用户要的是更合适的语气，不是听 AI 把自己的情绪念一遍。
 * 3. **不要分析用户的心情**。那会把一次语气调整变成廉价的心理咨询。
 *
 * 用户没有手动设置过任何情绪；这里的一切都来自模型对用户发言的判断，
 * 所以界面与提示词都必须允许「判断错了」。
 */
object MoodPrompt {
    const val BLOCK_TOKEN_BUDGET = 120

    private const val HEADER =
        "（以下是根据用户最近发言推断的当前语气，可能不准；请据此调整语气与篇幅，" +
            "不要点破这个判断，也不要在回答里分析用户的心情。）"

    fun render(
        state: MoodState?,
        now: Long,
        maxTokens: Int = BLOCK_TOKEN_BUDGET,
    ): String? {
        if (state == null || !state.isFresh(now)) return null
        val confidence = String.format(Locale.US, "%.2f", state.confidence)
        val body =
            "【推断的语气】" + state.label + "（置信度 " + confidence + "）\n" +
                "【建议语气】" + state.tone
        val block = HEADER + "\n" + body
        if (ContextManager.estimateTokens(block) <= maxTokens) return block
        // 超预算时只留最必要的一句：推断本身。120 token 下几乎不会走到这里，
        // 但预算是一道硬闸，不能因为「应该够」就不检查。
        val short = HEADER + "\n【推断的语气】" + state.label
        return short.takeIf { ContextManager.estimateTokens(it) <= maxTokens }
    }
}
