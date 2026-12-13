package com.dhhxfggg.pjm.domain.ai.memory

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelStore
import com.dhhxfggg.pjm.domain.ai.digest.CompletionOutcome
import com.dhhxfggg.pjm.domain.ai.digest.OneShotCompletion
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** 一次整理尝试的结论；分开报是为了让测试与日志都能说清「为什么没做」 */
enum class ConsolidateOutcome {
    /** 开关没开、模型没选，或长期记忆总开关关着 */
    SKIPPED_DISABLED,

    /** 新增的用户发言还不够，不值得为它花一次请求 */
    SKIPPED_TOO_SHORT,

    /** 待确认队列已满；先让用户处理，而不是继续堆 */
    SKIPPED_QUEUE_FULL,

    /** 请求完成；候选已经进队列（可能是 0 条） */
    DONE,

    /** 请求或解析失败；进度不动，下一轮再试 */
    FAILED,
}

/**
 * 从对话里整理「可能值得记住」的句子，放进待确认队列。
 *
 * ### 为什么是候选队列，而不是直接写进记忆
 * 记忆库一旦被自动写入污染，用户得逐条分辨哪些是自己认过的。
 * 候选队列把成本从「清理」换成「确认」，而且默认什么都不写。
 *
 * ### 为什么只喂用户说的话
 * 助手自己的回答里有大量「好的」「当然可以」和推测。把它们整理成记忆，
 * 等于让模型把自己的话当成用户的事实记下来 —— 一场对话会变成自我确认。
 *
 * ### 同样的输入不重复花钱
 * 每个会话记一个「整理到哪条消息」的游标，成功（包括整理出 0 条）才推进。
 * 失败不推进，下一轮重试；但重试只会在有新的用户发言时发生。
 */
@Singleton
class MemoryConsolidator
    @Inject
    constructor(
        private val chatDao: ChatDao,
        private val memoryStore: MemoryStore,
        private val candidates: MemoryCandidateStore,
        private val taskModels: AiTaskModelStore,
        private val completion: OneShotCompletion,
    ) {
        /**
         * 串行化：用户连发两条消息会触发两次。并行的话两路会读到同一个游标，
         * 把同一段对话各整理一遍 —— 多花一次钱，还可能产生重复候选。
         */
        private val mutex = Mutex()

        /**
         * 也许整理一次。永不抛异常：它在一次成功回答之后被调用，
         * 不该把聊天主流程带崩。
         */
        suspend fun maybeExtract(sessionId: String): ConsolidateOutcome {
            val settings = runCatching { taskModels.load() }.getOrNull() ?: return ConsolidateOutcome.SKIPPED_DISABLED
            if (!settings.consolidateReady) return ConsolidateOutcome.SKIPPED_DISABLED
            val providerId = settings.consolidateProviderId ?: return ConsolidateOutcome.SKIPPED_DISABLED
            val modelId = settings.consolidateModelId ?: return ConsolidateOutcome.SKIPPED_DISABLED
            val memorySettings = runCatching { memoryStore.loadSettings() }.getOrNull()
            // 总开关关着时，连「收集」都不该发生：用户关掉的是「它记得我」，
            // 不是「它暂时不用记忆」—— 偷偷攒候选同样违背这个开关。
            if (memorySettings?.masterEnabled != true) return ConsolidateOutcome.SKIPPED_DISABLED
            return mutex.withLock {
                runCatching {
                    run(sessionId, providerId, modelId)
                }.getOrElse {
                    PjmLogger.w(TAG, "整理记忆失败", it as? Exception)
                    ConsolidateOutcome.FAILED
                }
            }
        }

        private suspend fun run(
            sessionId: String,
            providerId: String,
            modelId: String,
        ): ConsolidateOutcome {
            if (candidates.load().pending.size >= MemoryCandidateStore.MAX_PENDING) {
                return ConsolidateOutcome.SKIPPED_QUEUE_FULL
            }
            val cursor = candidates.cursor(sessionId)
            // 倒序取最近若干条再翻正：只需要尾部，不需要整段会话
            val rows = chatDao.latestMessages(sessionId, HISTORY_LIMIT).asReversed()
            val fresh = rows.filter { it.id > cursor }
            val userRows = fresh.filter { it.role == ChatService.ROLE_USER && it.content.isNotBlank() }
            if (userRows.size < MIN_NEW_USER_MESSAGES) return ConsolidateOutcome.SKIPPED_TOO_SHORT

            val transcript = renderTranscript(userRows)
            if (transcript.isBlank()) return ConsolidateOutcome.SKIPPED_TOO_SHORT
            val book = memoryStore.load()
            val known = book.entries.map { MemoryCandidateParser.normalize(it.text) }.toSet()

            val request =
                buildPrompt(
                    profile = book.profile,
                    existing = book.entries.take(EXISTING_LIMIT).map { it.text },
                    transcript = transcript,
                )
            val outcome =
                completion.complete(
                    providerId = providerId,
                    modelId = modelId,
                    system = SYSTEM_PROMPT,
                    user = request,
                    maxTokens = 400,
                )
            val text =
                when (outcome) {
                    is CompletionOutcome.Failure -> {
                        PjmLogger.w(TAG, "整理请求失败：" + outcome.message)
                        return ConsolidateOutcome.FAILED
                    }
                    is CompletionOutcome.Success -> outcome.text
                }
            val drafts =
                MemoryCandidateParser
                    .parse(text)
                    .filterNot { MemoryCandidateParser.normalize(it.text) in known }
            candidates.enqueue(sessionId, drafts)
            // 成功就推进，哪怕一条没提取到：否则同一段对话会在下一轮再问一次。
            candidates.advanceCursor(sessionId, fresh.last().id)
            return ConsolidateOutcome.DONE
        }

        /**
         * 只取用户发言，每条截断。
         *
         * 截断是逐条而不是整段：整段截断会让后面的话题完全消失，
         * 逐条截断至少保留「聊过哪些事」的轮廓。
         */
        private fun renderTranscript(rows: List<ChatMessageEntity>): String {
            val lines = mutableListOf<String>()
            var used = 0
            for (row in rows) {
                val body = row.content.replace(Regex("\\s+"), " ").trim()
                if (body.isEmpty()) continue
                val line = "用户：" + body.take(MAX_ROW_CHARS)
                if (used + line.length + 1 > MAX_TRANSCRIPT_CHARS) break
                lines.add(line)
                used += line.length + 1
            }
            return lines.joinToString("\n")
        }

        private fun buildPrompt(
            profile: String,
            existing: List<String>,
            transcript: String,
        ): String =
            buildString {
                append("【已有记忆（不要重复）】\n")
                val known =
                    buildList {
                        profile.trim().takeIf { it.isNotEmpty() }?.let { add("用户画像：" + it) }
                        existing.forEach { add("- " + it) }
                    }
                if (known.isEmpty()) append("（无）\n") else known.forEach { append(it).append('\n') }
                append("\n【最近的用户发言】\n")
                append(transcript)
                append("\n\n请输出 0-3 行，每行一条，格式严格如下：\n")
                append("FACT: 用户明确说过的稳定事实或偏好（一句话，不超过 60 字）\n")
                append("NOTE: 从多轮发言里能看出的较长期状态或倾向（必须有多处依据，不确定就不写）\n")
                append("没有可提取的内容就只输出 NONE。\n")
                append("不要提取：一次性的任务、临时的时间地点、助手的回答、你的猜测。")
            }

        companion object {
            private const val TAG = "MemoryConsolidator"

            /** 至少攒够几条用户发言才值得花一次请求 */
            const val MIN_NEW_USER_MESSAGES = 3

            /** 一次读多少条历史；与摘要一致即可 */
            const val HISTORY_LIMIT = 200

            /** 单条发言进整理请求时的字符上限 */
            const val MAX_ROW_CHARS = 500

            /** 一次整理请求的输入上限 */
            const val MAX_TRANSCRIPT_CHARS = 6_000

            /** 带上多少条已有记忆，避免模型重复提出同一件事 */
            const val EXISTING_LIMIT = 30

            const val SYSTEM_PROMPT =
                "你在替一个长期聊天的助手整理记忆。只根据用户自己说过的话提取，" +
                    "不要从助手的回答里提取，也不要推断用户没说过的事。宁缺毋滥。"
        }
    }
