package com.dhhxfggg.pjm.domain.ai.mood

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelStore
import com.dhhxfggg.pjm.domain.ai.digest.CompletionOutcome
import com.dhhxfggg.pjm.domain.ai.digest.OneShotCompletion
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 用**手动选定**的模型判断用户当前语气。
 *
 * ### 为什么在发送前同步跑
 * 判断结果要影响**这一条**回答的语气，所以它必须在装配聊天请求之前完成。
 * 代价是每条消息多一次小请求、最多多等 [TIMEOUT_MS]；所以功能默认关，
 * 而且模型必须由用户自己选。
 *
 * ### 只喂用户自己说的话
 * 助手的「当然可以」「别难过」不代表用户的心情。把它们喂进去，
 * 模型会顺着自己的上一句话继续判断，越判越偏。
 *
 * ### 判断不出来是常态
 * 短句、陈述事实、纯附件消息都直接跳过，不花请求；模型输出 NONE 或置信度不够时
 * 返回 null，调用方保留上一条仍然新鲜的结果，或干脆不注入。
 */
@Singleton
class MoodAnalyzer
    @Inject
    constructor(
        private val chatDao: ChatDao,
        private val taskModels: AiTaskModelStore,
        private val completion: OneShotCompletion,
    ) {
        /**
         * 判断一次；任何失败都返回 null，绝不抛给聊天主流程。
         *
         * @param sessionId 当前会话（还没有会话时传空串，只根据这一句判断）
         * @param text 用户刚输入的这句话
         */
        suspend fun analyze(
            sessionId: String,
            text: String,
            now: Long = System.currentTimeMillis(),
        ): MoodState? {
            val current = text.trim()
            if (current.length < MIN_TEXT_CHARS) return null
            val settings = runCatching { taskModels.load() }.getOrNull() ?: return null
            if (!settings.moodReady) return null
            val providerId = settings.moodProviderId ?: return null
            val modelId = settings.moodModelId ?: return null

            val recent =
                runCatching {
                    chatDao
                        .latestMessages(sessionId, HISTORY_LIMIT)
                        .asReversed()
                        .filter { it.role == ChatService.ROLE_USER && it.content.isNotBlank() }
                        .takeLast(RECENT_USER_MESSAGES)
                        .map { it.content }
                }.getOrDefault(emptyList())

            val prompt = buildPrompt(recent, current)
            val outcome =
                runCatching {
                    withTimeoutOrNull(TIMEOUT_MS + 500) {
                        completion.complete(
                            providerId = providerId,
                            modelId = modelId,
                            system = SYSTEM_PROMPT,
                            user = prompt,
                            maxTokens = 120,
                            timeoutMillis = TIMEOUT_MS,
                        )
                    }
                }.getOrNull() ?: return null
            return when (outcome) {
                is CompletionOutcome.Failure -> {
                    PjmLogger.w(TAG, "心情判断失败：" + outcome.message)
                    null
                }
                is CompletionOutcome.Success -> MoodParser.parse(outcome.text, now)
            }
        }

        private fun buildPrompt(
            recent: List<String>,
            current: String,
        ): String =
            buildString {
                if (recent.isNotEmpty()) {
                    append("【最近的用户发言】\n")
                    recent.forEach { append("用户：").append(it.replace(Regex("\\s+"), " ").trim().take(MAX_ROW_CHARS)).append('\n') }
                }
                append("\n【当前这句】\n用户：")
                append(current.replace(Regex("\\s+"), " ").trim().take(MAX_ROW_CHARS))
                append("\n\n请判断用户当前的情绪语气。只依据用户自己说的话，不要依据助手的回答，")
                append("不要做心理诊断，也不要给建议。\n")
                append("输出严格三行：\n")
                append("MOOD: 一个词（平静/开心/疲惫/焦虑/低落/生气/兴奋）\n")
                append("TONE: 一个词（安慰/简洁/轻松/认真/中性）\n")
                append("CONFIDENCE: 0 到 1 的小数\n")
                append("看不出明显情绪就只输出 NONE。")
            }

        private companion object {
            const val TAG = "MoodAnalyzer"

            /** 一两个字的「嗯」「累」也值得判断，纯空消息不行 */
            const val MIN_TEXT_CHARS = 2

            const val HISTORY_LIMIT = 12

            const val RECENT_USER_MESSAGES = 3

            const val MAX_ROW_CHARS = 200

            /** 超过这个时间就当判断失败，不能让聊天一直等 */
            const val TIMEOUT_MS = 3_500L

            const val SYSTEM_PROMPT =
                "你在判断对话里用户当前的情绪语气。只做语气判断，不做心理诊断，不给建议。" +
                    "拿不准就输出 NONE。"
        }
    }
