package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.mood.MoodPrompt
import com.dhhxfggg.pjm.domain.ai.mood.MoodState

/**
 * 把数据库历史装配成一次 [AiRequest]。
 *
 * 从 ChatService 抽出的第一层：历史取多少、摘要怎么插、记忆/知识块放哪、
 * token 预算怎么裁，都在这里；ChatService 只决定「这一轮问什么」。
 */
internal class ChatRequestAssembler(
    private val chatDao: ChatDao,
    private val digestStore: SessionDigestStore,
    private val personaStore: AiPersonaStore,
    private val contextProvider: ChatContextProvider,
    private val attachmentNotes: (List<ChatAttachmentEntity>) -> String?,
) {
    suspend fun build(
        sessionId: String,
        streak: RepeatStreak? = null,
        inputImages: List<ToolImage> = emptyList(),
        currentText: String? = null,
        beforeId: Long = 0L,
        excludeIds: Set<Long> = emptySet(),
        toolImages: List<ToolImage> = emptyList(),
        contextWindow: Int? = null,
        mood: MoodState? = null,
    ): AiRequest {
        val rows =
            chatDao
                .latestMessages(sessionId, HISTORY_FETCH_LIMIT)
                .asReversed()
                .filter { beforeId <= 0L || it.id < beforeId }
                .filter { it.id !in excludeIds }

        val storedDigest = digestStore.load(sessionId)
        val digest = storedDigest?.takeIf { beforeId <= 0L || it.coveredThroughId < beforeId }
        val rowsToPack =
            if (digest == null) {
                rows
            } else {
                rows.filter { it.id > digest.coveredThroughId }
            }

        val budget =
            contextWindow
                ?.takeIf { it > 0 }
                ?.let { it * CONTEXT_BUDGET_NUMERATOR / CONTEXT_BUDGET_DENOMINATOR } ?: 0
        val packed =
            ContextManager.pack(
                items = rowsToPack,
                isNewRound = { it.role == ChatService.ROLE_USER },
                summarize = { row -> row.toSummaryLine() },
                maxTokens = budget,
                sizeOf = { row -> ContextManager.estimateTokens(row.content) + MESSAGE_OVERHEAD_TOKENS },
            )

        val messages =
            buildList {
                digest?.summary?.let {
                    add(AiMessage(role = AiTurn.ROLE_USER, content = ChatService.DIGEST_HEADER + it))
                }
                packed.summary?.let {
                    add(AiMessage(role = AiTurn.ROLE_USER, content = it))
                }
                val sessionAttachments = chatDao.attachmentsOfSession(sessionId)
                val attachNotes =
                    sessionAttachments
                        .groupBy { it.messageId }
                        .mapValues { (_, rows) -> attachmentNotes(rows) }
                val fileIdsByMessage =
                    sessionAttachments
                        .filter { !it.remoteFileId.isNullOrBlank() }
                        .groupBy { it.messageId }
                        .mapValues { (_, rows) -> rows.mapNotNull { it.remoteFileId } }
                packed.items.forEach { row ->
                    val note = if (row.role == ChatService.ROLE_USER) attachNotes[row.id] else null
                    add(row.toMessage(note, fileIdsByMessage[row.id].orEmpty()))
                }
                if (toolImages.isNotEmpty()) {
                    add(
                        AiMessage(
                            role = AiTurn.ROLE_USER,
                            content = "以下是工具刚取回的图片，请结合它们回答上面的问题。",
                            images = toolImages,
                        ),
                    )
                }
            }

        val base =
            buildString {
                append(ChatService.SYSTEM_PROMPT)
                append("\n\n")
                append(ToolEnvelope.instruction())
                if (streak != null && streak.shouldWarn()) {
                    append('\n')
                    append(streak.warningText())
                }
            }
        val persona = personaStore.resolve(chatDao.session(sessionId)?.personaId)
        val promptText = PersonaComposer.compose(base, persona)
        val inputText = currentText?.takeIf { inputImages.isNotEmpty() }
        val cue = currentText ?: rows.lastOrNull { it.role == ChatService.ROLE_USER }?.content
        val moodBlock = MoodPrompt.render(mood, System.currentTimeMillis())
        val extraBlocks =
            buildList {
                moodBlock?.let(::add)
                addAll(contextProvider.blocks(cue))
            }
        val historyWithExtras = contextProvider.inject(messages, extraBlocks, questionInHistory = inputText == null)
        val history =
            RequestBudget.trim(
                prompt = promptText,
                inputText = inputText,
                history = historyWithExtras,
                maxTokens = RequestBudget.hardLimit(contextWindow),
            )

        return AiRequest(
            task = AiTask.QA,
            prompt = promptText,
            history = history,
            inputText = inputText,
            inputImages = inputImages,
        )
    }

    private companion object {
        const val HISTORY_FETCH_LIMIT = 200
        const val CONTEXT_BUDGET_NUMERATOR = 3
        const val CONTEXT_BUDGET_DENOMINATOR = 4
        const val MESSAGE_OVERHEAD_TOKENS = 4
    }
}
