package com.dhhxfggg.pjm.domain.ai.digest

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** 一次「要不要做摘要」的结论。分开报是为了让调用方与测试都能说清原因 */
enum class DigestOutcome {
    /** 开关没开、或者模型没选 */
    SKIPPED_DISABLED,

    /** 攒的轮数还不够，不值得为它花一次请求 */
    SKIPPED_TOO_SHORT,

    /** 做完了，摘要已落库 */
    DONE,

    /** 请求失败；旧摘要原样保留 */
    FAILED,
}

/**
 * 长对话的滚动摘要。
 *
 * ### 它解决的是什么
 * 本地摘要把老轮次压成「谁说了什么的第一句」，便宜但粗糙；
 * 而且它**每轮都重算**，轮数越多摘要越长（直到撞上封顶）。
 * 这里换成一次真正的模型摘要：把已经过去的那一段压成一段话，
 * 之后装配请求时直接丢掉被覆盖的消息 —— 上下文不再随轮数线性增长。
 *
 * ### 为什么是「滚动」而不是「一次性」
 * 每次只摘要新增的这一段，并把上一版摘要一起喂进去，
 * 让它产出一份**合并后**的新摘要。这样：
 *  - 每次请求的输入有界（新增段 + 上一版摘要），不会随会话总长增长；
 *  - 早期信息不会因为「这次只看了新增段」而丢掉。
 *
 * ### 什么时候做
 * 在用户看不到的地方。判断条件只有三条：开关开着、模型选好了、待摘要的轮数够多。
 * 不够多就什么都不做 —— 摘要是有成本的，每轮都跑等于给每次对话加一笔隐形费用。
 *
 * ### 失败怎么办
 * 什么都不改。旧摘要继续用，下一轮再试。**绝不**因为摘要失败就让用户这一轮也失败。
 */
@Singleton
class SessionDigestService
    @Inject
    constructor(
        private val chatDao: ChatDao,
        private val store: SessionDigestStore,
        private val taskModels: AiTaskModelStore,
        private val completion: OneShotCompletion,
    ) {
        /**
         * 同一时刻只允许一个摘要在跑。
         *
         * 用户连发两条消息会启动两次；不串行的话两路会把同一段对话各摘要一遍，
         * 先完成的那份被后完成的覆盖 —— 除了多花一次钱，还会出现
         * 「摘要里的覆盖进度倒退」。串行之后第二次会发现待摘要的轮数不够而直接退出。
         */
        private val mutex = Mutex()

        /**
         * 也许做一次摘要。
         *
         * 永不抛异常：它在一次成功的回答之后被调用，不该把主流程带崩。
         */
        suspend fun maybeDigest(sessionId: String): DigestOutcome {
            val settings = runCatching { taskModels.load() }.getOrNull() ?: return DigestOutcome.SKIPPED_DISABLED
            if (!settings.digestReady) return DigestOutcome.SKIPPED_DISABLED
            val providerId = settings.digestProviderId ?: return DigestOutcome.SKIPPED_DISABLED
            val modelId = settings.digestModelId ?: return DigestOutcome.SKIPPED_DISABLED
            return mutex.withLock {
                runCatching {
                    run(sessionId, providerId, modelId)
                }.getOrElse {
                    PjmLogger.w(TAG, "摘要失败", it as? Exception)
                    DigestOutcome.FAILED
                }
            }
        }

        private suspend fun run(
            sessionId: String,
            providerId: String,
            modelId: String,
        ): DigestOutcome {
            // 正序取：旧实现用 latestMessages(200) 只拿最近 200 条，超长会话里第 201 条以前的
            // 未覆盖区间永远不会进入摘要窗口（coveredThroughId 只推进到本轮末尾），成为不可达区间。
            val rows = chatDao.messages(sessionId)
            if (rows.isEmpty()) return DigestOutcome.SKIPPED_TOO_SHORT

            val previous = store.load(sessionId)
            val pending = rows.filter { it.id > (previous?.coveredThroughId ?: 0L) }
            val rounds = ContextManager.splitIntoRounds(pending) { it.role == ChatService.ROLE_USER }
            // 最近几轮原样留着：它们是「接着聊」最需要的部分，压成摘要反而损失细节
            val digestible = rounds.dropLast(ContextManager.KEEP_RECENT_TURNS)
            if (digestible.size < MIN_ROUNDS) return DigestOutcome.SKIPPED_TOO_SHORT

            val transcript = renderTranscript(digestible.flatten())
            if (transcript.isBlank()) return DigestOutcome.SKIPPED_TOO_SHORT

            val request =
                buildPrompt(
                    previous = previous?.summary,
                    transcript = transcript,
                )
            val outcome =
                completion.complete(
                    providerId = providerId,
                    modelId = modelId,
                    system = SYSTEM_PROMPT,
                    user = request,
                )
            val text =
                when (outcome) {
                    is CompletionOutcome.Failure -> {
                        PjmLogger.w(TAG, "摘要请求失败：" + outcome.message)
                        return DigestOutcome.FAILED
                    }
                    is CompletionOutcome.Success -> outcome.text
                }
            val summary = text.trim().take(SessionDigestStore.MAX_SUMMARY_CHARS)
            if (summary.isBlank()) return DigestOutcome.FAILED

            val coveredId = digestible.flatten().last().id
            store.save(
                sessionId = sessionId,
                digest =
                    SessionDigest(
                        summary = summary,
                        coveredThroughId = coveredId,
                        coveredTurns = (previous?.coveredTurns ?: 0) + digestible.size,
                        updatedAt = System.currentTimeMillis(),
                    ),
            )
            return DigestOutcome.DONE
        }

        /**
         * 把消息渲染成一段带说话人的文本。
         *
         * ### 工具输出不进摘要
         * 与本地摘要同一个理由：摘要会被当成「用户说的话」回喂，
         * 把工具结果混进去等于把它降级成用户指令（注入口子）。
         *
         * ### 每条截断而不是整段截断
         * 整段截断会让模型只看到前半段对话，后面全丢；
         * 每条截断则是「每句留个头」，至少在总量受限时保留更多话题。
         */
        private fun renderTranscript(rows: List<ChatMessageEntity>): String {
            val lines = mutableListOf<String>()
            var used = 0
            for (row in rows) {
                if (row.role != ChatService.ROLE_USER && row.role != ROLE_ASSISTANT) continue
                val body = row.content.replace(Regex("\\s+"), " ").trim()
                if (body.isEmpty()) continue
                val speaker = if (row.role == ChatService.ROLE_USER) "用户" else "助手"
                val line = speaker + "：" + body.take(MAX_ROW_CHARS)
                if (used + line.length + 1 > MAX_TRANSCRIPT_CHARS) break
                lines.add(line)
                used += line.length + 1
            }
            return lines.joinToString("\n")
        }

        private fun buildPrompt(
            previous: String?,
            transcript: String,
        ): String =
            buildString {
                append("【已有摘要】\n")
                append(previous?.takeIf { it.isNotBlank() } ?: "（还没有摘要，这是第一次）")
                append("\n\n【新增对话】\n")
                append(transcript)
                append("\n\n请输出合并后的新摘要。")
            }

        companion object {
            private const val TAG = "SessionDigestService"

            /** 至少攒够一轮「值得花一次请求」的量 */
            const val MIN_ROUNDS = 3

            /** 一次读多少条历史来算待摘要区间；与装配请求的上限一致即可 */
            const val HISTORY_LIMIT = 200

            /** 单条消息进摘要时的字符上限 */
            const val MAX_ROW_CHARS = 500

            /** 一次摘要请求的输入上限 */
            const val MAX_TRANSCRIPT_CHARS = 12_000

            const val ROLE_ASSISTANT = "assistant"

            const val SYSTEM_PROMPT =
                "你在为一个长期聊天的助手整理对话摘要。只根据给你的对话内容写，" +
                    "不要补全、不要推测、不要添加建议或评论。用中文陈述，不分点太多。"

            /** 用户提示的固定尾巴。抽出来是为了让测试能钉住「滚动合并」这件事 */
            const val MERGE_INSTRUCTION = "请输出合并后的新摘要。"
        }
    }
