package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.db.ChatRequestSnapshot
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigest
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.mood.MoodPrompt
import com.dhhxfggg.pjm.domain.ai.mood.MoodState

/**
 * 把数据库历史装配成一次 [AiRequest]。
 *
 * 从 ChatService 抽出的第一层：历史取多少、摘要怎么插、记忆/知识块放哪、
 * token 预算怎么裁，都在这里；ChatService 只决定「这一轮问什么」。
 *
 * 持久化依赖（DAO / DataStore 存储）通过协作者函数注入：生产构造仍接收原对象，
 * 纯 JVM 测试可用 lambda 提供快照、摘要、人格与上下文块，不需要 Android/DataStore。
 */
internal class ChatRequestAssembler(
    private val loadSnapshot: suspend (String, Int) -> ChatRequestSnapshot,
    private val loadDigest: suspend (String) -> SessionDigest?,
    private val resolvePersona: suspend (String?) -> AiPersona,
    private val loadContextBlocks: suspend (String?) -> List<String>,
    private val injectContext: (List<AiMessage>, List<String>) -> List<AiMessage>,
    private val attachmentNotes: (List<ChatAttachmentEntity>) -> String?,
    private val pluginHints: (String?) -> List<String> = { emptyList() },
) {
    constructor(
        chatDao: ChatDao,
        digestStore: SessionDigestStore,
        personaStore: AiPersonaStore,
        contextProvider: ChatContextProvider,
        attachmentNotes: (List<ChatAttachmentEntity>) -> String?,
        pluginHints: (String?) -> List<String> = { emptyList() },
    ) : this(
        loadSnapshot = { sessionId, limit -> chatDao.requestSnapshot(sessionId, limit) },
        loadDigest = { sessionId -> digestStore.load(sessionId) },
        resolvePersona = { personaId -> personaStore.resolve(personaId) },
        loadContextBlocks = { cue -> contextProvider.blocks(cue) },
        injectContext = { messages, blocks -> contextProvider.inject(messages, blocks) },
        attachmentNotes = attachmentNotes,
        pluginHints = pluginHints,
    )

    suspend fun build(
        sessionId: String,
        streak: RepeatStreak? = null,
        inputImages: List<ToolImage> = emptyList(),
        currentText: String? = null,
        beforeId: Long = 0L,
        excludeIds: Set<Long> = emptySet(),
        toolImages: List<ToolImage> = emptyList(),
        contextWindow: Int? = null,
        contextBudget: ChatContextBudget.Mode = ChatContextBudget.Mode.STANDARD,
        mood: MoodState? = null,
    ): AiRequest {
        // 一次事务读出消息、附件、会话人格：避免每轮三次独立查询，也避免快照撕裂
        val snapshot = loadSnapshot(sessionId, HISTORY_FETCH_LIMIT)
        val rows =
            snapshot.messages
                .asReversed()
                .filter { beforeId <= 0L || it.id < beforeId }
                .filter { it.id !in excludeIds }

        val storedDigest = loadDigest(sessionId)
        val digest = storedDigest?.takeIf { beforeId <= 0L || it.coveredThroughId < beforeId }
        val rowsToPack =
            if (digest == null) {
                rows
            } else {
                rows.filter { it.id > digest.coveredThroughId }
            }

        val budget = ChatContextBudget.historyBudget(contextBudget, contextWindow)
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
                val sessionAttachments = snapshot.attachments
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

        // ### system 提示词必须逐轮稳定
        // 服务商的前缀缓存按请求开头连续相同的 token 命中。这里只拼固定内容（基础指令、
        // 工具数据边界、人格）；重复调用提醒等随轮次变化的内容一律不进 system，
        // 否则同一会话的每一轮都要从 system 重新计费。
        val base =
            buildString {
                append(ChatService.SYSTEM_PROMPT)
                append("\n\n")
                append(ToolEnvelope.instruction())
            }
        val persona = resolvePersona(snapshot.session?.personaId)
        val promptText = PersonaComposer.compose(base, persona)
        val inputText = currentText?.takeIf { inputImages.isNotEmpty() }
        val cue = currentText ?: rows.lastOrNull { it.role == ChatService.ROLE_USER }?.content
        val moodBlock = MoodPrompt.render(mood, System.currentTimeMillis())
        // 本轮的动态上下文全部收进「末尾本轮用户消息的尾部」：语气 → 记忆/知识检索 → 重复调用提醒。
        // 前 N-1 轮历史保持与上一轮请求逐字节相同，动态内容只影响请求最末端的前缀缓存。
        val dynamicBlocks =
            buildList {
                moodBlock?.let(::add)
                addAll(loadContextBlocks(cue))
                addAll(pluginHints(cue))
                if (streak != null && streak.shouldWarn()) add(streak.warningText())
            }
        val historyWithExtras = injectContext(messages, dynamicBlocks)
        // 有图时本轮提问走 inputText（随图合并发出）：它要与 history 里那条副本拼上同一段后缀，
        // 否则 RemoteAiProvider 认不出「同一句话」而把问题发两遍（见 ChatAttachmentPreparer.userContentWithAttachments）。
        val inputTextWithExtras =
            inputText?.let { text ->
                ChatContextProvider.mergedBlockText(dynamicBlocks)?.let { text + ChatContextProvider.BLOCK_SEPARATOR + it } ?: text
            }
        val history =
            RequestBudget.trim(
                prompt = promptText,
                inputText = inputTextWithExtras,
                history = historyWithExtras,
                maxTokens = RequestBudget.hardLimit(contextWindow),
            )

        return AiRequest(
            task = AiTask.QA,
            prompt = promptText,
            history = history,
            inputText = inputTextWithExtras,
            inputImages = inputImages,
        )
    }

    private companion object {
        const val HISTORY_FETCH_LIMIT = 200
        const val MESSAGE_OVERHEAD_TOKENS = 4
    }
}
