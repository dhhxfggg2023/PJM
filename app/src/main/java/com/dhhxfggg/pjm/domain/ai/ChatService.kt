package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticRetrieval
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.gate.PolicyGate
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgePrompt
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryPrompt
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.mood.MoodPrompt
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import com.dhhxfggg.pjm.domain.ai.search.SearchAccessResolver
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * 聊天编排：把「模型提议 → 闸门裁决 → 工具执行 → 结果回喂模型」串起来。
 *
 * ### 不变式
 * 模型**只提议**工具调用，不直接产生副作用；
 * 裁决由 [PolicyGate] 做（确定性本地规则，不依赖模型判断）；
 * 执行只走已注册的工具 —— 第一阶段全是只读的。
 *
 * ### 对话历史只有一个所有者
 * 历史**一律从数据库读**，不另存一份内存副本。
 * 工具结果也落库，工具那一轮结束后的下一次请求重新读库就能带上它 ——
 * 内存副本与数据库并存时，两边迟早不一致。
 *
 * ### 轮次上限与结束原因
 * 模型可能反复要求调工具。没有上限就会变成死循环（每次都「再查一条」），
 * 所以最多 [MAX_TOOL_ROUNDS] 轮。
 *
 * **结束原因要编码进返回值**：模型正常答完、步数耗尽、用户取消、调用出错 ——
 * 这四件事对用户是完全不同的，不能都归成「成功」。界面上「步数耗尽」
 * 应该提示「AI 反复调用同一个操作，已停止」，而不是假装答完了。
 */
@Singleton
class ChatService
    @Inject
    constructor(
        private val chatDao: ChatDao,
        private val providerRegistry: AiProviderRegistry,
        private val toolRegistry: AiToolRegistry,
        private val policyStore: AgentPolicyStore,
        private val personaStore: AiPersonaStore,
        private val searchAccess: SearchAccessResolver,
        private val imageStore: ChatImageStore,
        private val attachmentStore: ChatAttachmentStore,
        private val cabinetFiles: CabinetFileLocator,
        private val providerStore: AiProviderStore,
        private val fileUploader: AiFileUploader,
        private val memoryStore: MemoryStore,
        private val knowledgeStore: KnowledgeStore,
        private val semanticRetrieval: SemanticRetrieval,
        private val toolPreferences: ToolPreferencesStore,
        private val digestStore: SessionDigestStore,
    ) {
        /**
         * 一次待批准的请求。
         *
         * @property id 请求标识（用于应答时对上号）
         * @property toolName 工具名（界面显示用）
         * @property description 给用户看的一句话：这个操作要做什么
         * @property impact 说明可不可逆
         */
        data class ApprovalRequest(
            val id: String,
            val toolName: String,
            val description: String,
            val impact: String,
            /**
             * 这一轮属于哪个会话。
             *
             * 「本次会话内不再询问」的授权**只在这个会话里生效**：没有它时
             * [sessionGrants] 只能按工具名记账，用户在 A 会话点的「本次允许」
             * 会让 B 会话的同类操作也静默执行 —— 授权边界比文案承诺的宽。
             */
            val sessionId: String,
        )

        /** 正在等待用户决定的请求；null = 没有 */
        private val _pendingApproval = MutableStateFlow<ApprovalRequest?>(null)
        val pendingApproval: StateFlow<ApprovalRequest?> = _pendingApproval.asStateFlow()

        /**
         * 审批串行化：同一时刻只向用户展示一个待批请求。
         * 多个会话并发触发工具时，后来的请求等前一个处理完再展示；
         * 否则单槽 [_pendingApproval] 会被后一个会话覆盖，前一个协程永远等不到应答。
         */
        private val approvalMutex = Mutex()

        /**
         * 等待用户对某次工具调用做出决定。
         *
         * 用 [CompletableDeferred] 而不是回调：等待期间协程挂起，
         * 用户随时可能取消那一轮（协程被取消时 deferred 也被取消，
         * 不会有「工具已经执行但状态没更新」的空档）。
         */
        private suspend fun awaitApproval(
            sessionId: String,
            toolName: String,
            description: String,
            impact: String,
        ): Boolean =
            approvalMutex.withLock {
                val id = UUID.randomUUID().toString()
                val deferred = CompletableDeferred<Boolean>()
                _pendingApproval.value =
                    ApprovalRequest(id = id, toolName = toolName, description = description, impact = impact, sessionId = sessionId)
                pendingResponder = deferred
                try {
                    deferred.await()
                } finally {
                    pendingResponder = null
                    _pendingApproval.value = null
                }
            }

        /**
         * 用户对当前待批准的请求做出决定。
         *
         * @param approved true = 允许这一次
         * @param rememberForSession true = 本会话内同类操作不再询问
         */
        fun respondToApproval(
            approved: Boolean,
            rememberForSession: Boolean = false,
            /** 当前界面所在会话；非空时必须与待批请求一致，防止 A 会话的批准落到 B 会话 */
            sessionId: String? = null,
        ) {
            val request = _pendingApproval.value ?: return
            if (sessionId != null && request.sessionId != sessionId) return
            if (rememberForSession && approved) {
                sessionGrants.grant(request.sessionId, request.toolName)
            }
            pendingResponder?.complete(approved)
        }

        /**
         * 当前待批请求的应答通道。
         *
         * 同一时刻只会有一个待批请求（工具调用是串行的），用一个字段就够。
         */
        @Volatile
        private var pendingResponder: CompletableDeferred<Boolean>? = null

        /**
         * 各会话内已授权的工具名（不再逐次询问）。
         *
         * **按会话分键**：这是「本会话内不再询问」的字面含义。用一个全局 Set
         * 会让授权跨会话泄漏 —— 进程活着的整个期间都复用，切会话也不清。
         * 记账与清理都收在 [SessionGrants] 里，别在这里再放一份平行状态。
         */
        private val sessionGrants = SessionGrants()

        /** 新建会话 */
        suspend fun createSession(firstMessage: String): ChatSessionEntity {
            val now = System.currentTimeMillis()
            val session =
                ChatSessionEntity(
                    id = UUID.randomUUID().toString(),
                    title = titleOf(firstMessage),
                    createdAt = now,
                    updatedAt = now,
                )
            chatDao.insertSession(session)
            return session
        }

        /** 会话列表 */
        suspend fun sessions(): List<ChatSessionEntity> = chatDao.sessions()

        /** 会话里的消息 */
        suspend fun messages(sessionId: String): List<ChatMessageEntity> = chatDao.messages(sessionId)

        /**
         * 会话里的附件，**按消息 id 分组**。
         *
         * 一条 join 查询取回整个会话的附件，界面按 messageId 分组渲染。
         * 每条消息各查一次就是 N+1：一屏 50 条消息要 51 次查询，
         * 而其中绝大多数是空的。附件数量只与消息条数有关，
         * 与资源柜里有几万个文件无关。
         */
        suspend fun attachmentsOf(sessionId: String): Map<Long, List<ChatAttachment>> = chatDao.attachmentsOfSession(sessionId).groupBy({ it.messageId }, { it.toModel() })

        /** 单条消息的附件 */
        suspend fun attachmentsOfMessage(messageId: Long): List<ChatAttachment> = chatDao.attachmentsOfMessage(messageId).map { it.toModel() }

        /**
         * 本地附件的磁盘文件。
         *
         * ### 为什么两个目录都查
         * v27 之前的历史附件只记在 `chat_messages.imagePath` 上，字节在
         * `chat_images/`；新附件在 `chat_attachments/`。迁移把老行转成了附件行，
         * 但没有搬动字节 —— 查一个目录会让老消息里的图点开变成空白。
         */
        fun localAttachmentFile(name: String): java.io.File? = attachmentStore.file(name) ?: imageStore.file(name)

        /** 某个会话指定的人格 id；null = 跟随全局默认 */
        suspend fun sessionPersonaId(sessionId: String): String? = chatDao.session(sessionId)?.personaId

        /** 给某个会话指定人格；传 null = 退回跟随全局默认 */
        suspend fun setSessionPersona(
            sessionId: String,
            personaId: String?,
        ) = chatDao.setSessionPersona(sessionId, personaId)

        /** 删除会话 */
        suspend fun deleteSession(sessionId: String) {
            // 先收文件名再删行：行删掉之后就查不出这个会话有哪些附件了，
            // 那些文件会永远留在应用目录里。
            chatDao.imagePathsOf(sessionId).forEach(imageStore::delete)
            chatDao.localNamesOf(sessionId).forEach { name ->
                attachmentStore.delete(name)
                imageStore.delete(name)
            }
            chatDao.deleteSession(sessionId)
            // 摘要跟着会话走：会话删了还留着它，等于把对话内容换个形式继续存着
            digestStore.remove(sessionId)
            // 会话没了，它的「本次允许」也就没有意义了；留着只是让 Map 长大
            sessionGrants.forget(sessionId)
        }

        /** 清空全部聊天记录 */
        suspend fun clearAll() {
            // 先删文件再删行：反过来的话行没了、文件名查不出，图片会永远留在目录里。
            imageStore.clearAll()
            attachmentStore.clearAll()
            chatDao.clearAllChat()
            digestStore.clearAll()
            sessionGrants.clear()
        }

        /**
         * 丢弃从某条消息起（含）到末尾的全部消息。
         *
         * 供「插话打断 / 停止生成」回滚被中断的那一轮：
         * 那轮的用户提问与已执行的工具回执都已落库，但回答没生成（取消时 finish 不执行）。
         * 从用户消息 id 起整段删掉，历史里就像这次提问没发生过。
         *
         * 图片文件也一并清掉：提问可能带图，消息删了图片不能成为孤儿留在目录里。
         */
        suspend fun discardFrom(
            sessionId: String,
            fromMessageId: Long,
        ) {
            val doomed = chatDao.messages(sessionId).filter { it.id >= fromMessageId }
            doomed.forEach { it.imagePath?.let(imageStore::delete) }
            // 附件的本地字节同样要清：消息删了、文件留下就是永久占着磁盘
            doomed
                .flatMap { row -> chatDao.attachmentsOfMessage(row.id) }
                .mapNotNull { it.localName }
                .forEach { name ->
                    attachmentStore.delete(name)
                    imageStore.delete(name)
                }
            chatDao.deleteMessagesFrom(sessionId, fromMessageId)
        }

        /** 读一张聊天附图；文件名来自 [ChatMessageEntity.imagePath] */
        fun loadImage(name: String): ByteArray? = imageStore.load(name)

        /**
         * 重新生成：用同样的输入再问一次，成功后替换掉原来那条回答。
         *
         * ### 为什么要替换而不是追加
         * 追加的话，同一个问题会在对话里出现两个答案，
         * 而**下一次请求的上下文里会同时带上这两个答案** ——
         * 模型会以为自己已经答过一遍，于是开始「补充说明」而不是重新回答。
         * 重新生成的语义是「刚才那次不算数」，所以旧的必须消失。
         *
         * ### 为什么删除发生在**成功之后**
         * 先删再问的话，请求一旦失败（断网、401、服务不可用），原来的回答已经
         * 被物理删除且无法回滚 —— 用户点一下「重新生成」，反而永久丢掉了上一轮答案。
         * 所以这里先保留旧回答、把请求的历史截止到目标之前，等新回答真的拿到手，
         * 才在同一个位置删旧插新。
         *
         * ### 为什么不复用 [send]
         * [send] 会**再插一条用户消息** —— 而那条消息本来就在库里（我们正是从它
         * 拿到输入的）。复用 [send] 会让同一个问题在对话里出现两次。
         * 所以这里直接调 [ask]：那条用户消息已经在库里了，不用再插。
         *
         * @param sessionId 会话
         * @param messageId 要重新生成的那条助手消息的 id
         */
        suspend fun regenerate(
            sessionId: String,
            messageId: Long,
            /** 当前模型的上下文窗口（token）；null = 模型没声明 */
            contextWindow: Int? = null,
            /** AI 对用户当前语气的判断；null = 不注入 */
            mood: MoodState? = null,
            onDelta: (String) -> Unit = {},
            onReset: () -> Unit = {},
        ): ChatResult {
            if (providerRegistry.providers().isEmpty()) AiStartupGate.awaitReady()
            val messages = chatDao.messages(sessionId)
            val target =
                messages.firstOrNull { it.id == messageId }
                    ?: return ChatResult.Failed("找不到要重新生成的消息")
            // ### 只能重新生成**最后一条**回答
            // [replaceFrom] = target.id 会删掉 target 及其之后的**全部**消息
            // （`ChatDao.deleteMessagesFrom` 的条件是 `id >= :fromId`）。
            // 对历史中间某条重新生成，等于静默删掉它之后的整段对话 ——
            // 用户点的是「重答这一条」，丢的是后面十几轮。
            //
            // 界面上只对最后一条渲染按钮，但那只是第一道栅栏；真正拦住调用方的是这里。
            val tail = messages.count { it.id > target.id }
            if (tail > 0) {
                return ChatResult.Failed("只能重新生成最后一条回答 —— 这条之后还有 $tail 条消息")
            }
            // 往上找最近的一条用户消息：那就是这次的输入
            val userMessage =
                messages
                    .filter { it.id < target.id && it.role == ROLE_USER }
                    .lastOrNull() ?: return ChatResult.Failed("找不到对应的提问")
            // 用户消息还在库里（我们没删它），所以直接问，不再插一条。
            // 文本与图片都要显式带上：那条用户消息在库里记着自己的附件，
            // 重生成要发的是**同一张**，而不是重新挑一张。
            val userAttachments = chatDao.attachmentsOfMessage(userMessage.id)
            val imageInputs = visionInputsOf(userAttachments)
            // ### 上一轮的工具输出要整段作废
            //
            // 旧回答前面的工具输出不能留在上下文里：
            // 重新生成后那条输出对应的 assistant tool_calls 是装配时**合成**的、参数为空，
            // 模型会以为自己已经查过工具，并据此给出基于**已作废**数据的答案。
            //
            // 用**显式的 id 集合**排除，而不是靠 id 边界：
            // 边界（`beforeId`）会连带挡掉新一轮自己的提问与工具输出，
            // 而新一轮的工具输出 id 更大，边界挡不住。
            //
            // 排除范围 = 本轮提问之后、旧回答及之前的那一段。
            val staleIds =
                messages
                    .filter { it.id > userMessage.id && it.id < target.id }
                    .map { it.id }
                    .toSet()
            return ask(
                sessionId = sessionId,
                inputImages = imageInputs,
                currentText = userContentWithAttachments(userMessage.content, userAttachments),
                contextWindow = contextWindow,
                // 历史只带到这条提问为止：否则模型会看到那次「不算数」的旧回答，
                // 于是开始给已有答案做补充，而不是重新回答。
                beforeId = target.id,
                // 旧工具输出单独排除：它排在旧回答**之前**，id 边界挡不住。
                excludeIds = staleIds,
                // 新回答到手后才删旧尾巴，失败时旧回答原样保留。
                replaceFrom = target.id,
                mood = mood,
                onDelta = onDelta,
                onReset = onReset,
            )
        }

        /**
         * 发送一条用户消息并拿到 AI 回复。
         *
         * @param attachments 随这条消息一起发出去的附件（0..N）。见 [OutgoingAttachment]：
         *   资源柜来源的**只记引用**，相册/选择器来源的字节落一份到应用私有目录。
         *   其中第一张本地图片会成为模型的视觉输入。
         * @param onDelta 流式增量回调；工具调用轮次里也会回调（模型可能边说边要工具）
         * @param onReset 清空界面上的流式缓冲：某轮正文之后紧跟工具提议时，
         *   那段正文不是最终答案，要撤掉重来，否则两段会连成一段。
         * @param onUserMessageStored 提问已落库的回调，参数是会话 id 与**这条提问的消息 id**。
         *   **必须在开始请求之前调用**：界面要立刻显示这句提问，
         *   否则用户要等整段回答生成完才看到自己问了什么。
         *   消息 id 必须由这里给出：调用方要拿它当「取消这轮时从哪删起」的锚点，
         *   让调用方自己去库里回读猜一条（曾经就是「最后一条 user 消息」），
         *   会在并发写入时猜错，而且每次发送都要全表读一遍。
         */
        suspend fun send(
            sessionId: String,
            text: String,
            attachments: List<OutgoingAttachment> = emptyList(),
            /** 当前模型的上下文窗口（token）；null = 模型没声明，退回纯轮数策略 */
            contextWindow: Int? = null,
            /** AI 对用户当前语气的判断；null = 不注入 */
            mood: MoodState? = null,
            /**
             * 延迟到用户消息落库/显示之后再执行的语气判断。
             * 界面用它把「显示自己刚发的话」与「最多 4 秒的心情请求」解耦。
             * null = 直接用 [mood]。
             */
            moodProvider: (suspend () -> MoodState?)? = null,
            onDelta: (String) -> Unit = {},
            onReset: () -> Unit = {},
            onUserMessageStored: suspend (String, Long) -> Unit = { _, _ -> },
        ): ChatResult {
            if (providerRegistry.providers().isEmpty()) AiStartupGate.awaitReady()
            val now = System.currentTimeMillis()
            // 本地附件先落盘再写行：先写行后落盘的话，落盘失败会留下一条指向不存在文件的记录，
            // 界面每次渲染都要处理一次「读不出来」。
            //
            // 落盘失败不阻断发送：那一行照样建，`localName` 留空，
            // 气泡上显示成「文件已失效」。把整条消息拒掉更糟 ——
            // 用户看到的是「点了发送什么都没发生」，而文字其实是可以发出去的。
            val prepared =
                attachments.map { out ->
                    val localName = (out as? OutgoingAttachment.Bytes)?.let { persistBytes(it) }
                    val row = out.toRow(localName = localName, createdAt = now)
                    // 文本类附件在**落库那一刻**把正文取下来存进行里：
                    // 之后每轮装配请求都直接用，不再读盘、不再猜编码。
                    row.copy(text = extractText(row, out))
                }
            // 消息行与附件行必须在同一个事务里：分开写的话，中间崩掉会留下
            // 「有提问、没附件」的记录，而用户明确发过附件。
            val storedId =
                chatDao.insertUserMessage(
                    message =
                        ChatMessageEntity(
                            sessionId = sessionId,
                            role = ROLE_USER,
                            content = text,
                            createdAt = now,
                        ),
                    attachments = prepared,
                )
            chatDao.touchSession(sessionId, now)
            try {
                // 落库之后、请求之前回读一次：此时界面上就有这句提问了。
                onUserMessageStored(sessionId, storedId)
                // 语气判断放在「消息已显示」之后；它失败/超时只影响本轮语气，不拖慢发送。
                val effectiveMood =
                    if (moodProvider == null) {
                        mood
                    } else {
                        try {
                            moodProvider.invoke() ?: mood
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            PjmLogger.w(TAG, "语气判断失败，本轮不注入", e)
                            mood
                        }
                    }
                // 文档直传：把 PDF 先传到服务端换 file_id（耗时在解析上，可能要一分多钟）。
                // 失败不阻断发送 —— 请求里没有引用时，装配阶段会退回「渲染成图片」。
                // 但**取消不是失败**：它必须原样抛出去，否则「停止」会被当成一次
                // 普通的「文档上传失败」记日志，然后继续往下走一路撞到取消为止
                // （下面的 catch 拿到的就不是最开始那次取消，清理也白做）。
                runCatching { uploadDocuments(storedId) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        PjmLogger.w(TAG, "文档上传失败，退回渲染成图片", e)
                    }
                return ask(
                    sessionId = sessionId,
                    inputImages = visionInputsOf(prepared),
                    // 文本交给 ask：有图时它要与图合并，无图时它已在 history 里。
                    // 这里带上附件说明，是为了让「有图 + 有附件」那条去重分支认得出
                    // history 里同一句话（见 RemoteAiProvider 的 currentTurnDedupIndex）。
                    currentText = userContentWithAttachments(text, prepared),
                    contextWindow = contextWindow,
                    mood = effectiveMood,
                    onDelta = onDelta,
                    onReset = onReset,
                )
            } catch (cancel: CancellationException) {
                // ### 取消时由**落库的这一层**删掉这笔提问
                // 只有这里在插库的同一段代码里拿得到 id。交给界面层删是错的：
                // 它只能事后回库读「最后一条 user 消息」，而取消若落在插库之后、
                // 回调之前，它读到的还是上一条 —— 库里就留下一条永远没有回答的提问。
                //
                // NonCancellable 是必须的：协程此刻已经是取消态，普通挂起调用会
                // 立刻再抛一次 CancellationException，删除根本执行不到。
                withContext(NonCancellable) {
                    runCatching { discardFrom(sessionId, storedId) }
                }
                throw cancel
            }
        }

        /**
         * 把这条消息里的 PDF 上传到服务端，换回 `file_id` 存进附件行。
         *
         * ### 为什么只传 PDF
         * 纯文本类文件已经内联进请求正文（便宜、即时），图片走视觉输入；
         * 只有 PDF 这类**二进制排版文档**才需要服务端解析。
         * 传一个服务端不支持的类型只会换来 400，还会让整轮请求失败。
         *
         * ### 为什么失败不报错
         * 上传失败（网关不支持 `/files`、解析超时、配额不足）只该降级：
         * 装配阶段发现没有 `file_id`，会自动把 PDF 前几页渲染成图片发出去。
         * 让整条消息发不出去，比「看不了 PDF」严重得多。
         */
        private suspend fun uploadDocuments(messageId: Long) {
            val profile = providerStore.loadActive() ?: return
            if (!profile.nativeFiles) return
            val targets =
                chatDao
                    .attachmentsOfMessage(messageId)
                    .filter { it.remoteFileId.isNullOrBlank() && isPdf(it) }
            if (targets.isEmpty()) return
            targets.forEach { row ->
                val file = fileOf(row) ?: return@forEach
                val id =
                    fileUploader.upload(
                        baseUrl = profile.baseUrl,
                        profileId = profile.id,
                        purpose = profile.filePurpose,
                        file = file,
                        mime = "application/pdf",
                    ) ?: return@forEach
                chatDao.setRemoteFileId(row.id, id)
            }
        }

        /**
         * 从工具回执里认出「AI 要发给用户的文件」。
         *
         * ### 两种来源
         * - `sent`：库内路径，只记引用（与用户从资源柜发附件同一个语义）；
         * - `sent_content` + `sent_name`：AI 生成的内容，落一份到聊天私有目录。
         *   这条路将来也能承载「从网上找到的文件」—— 对用户来说都是「AI 发给我一个文件」。
         *
         * ### 为什么解析工具回执而不是让工具直接写库
         * 工具的执行结果是**给模型看的**，聊天记录是**给用户看的**，两者不能混：
         * 让工具自己往 chat_messages 里插行，等于把「模型提议 → 领域层执行」
         * 这条边界拆了，工具就获得了往对话里塞内容的能力。
         *
         * 字段名是工具与本函数之间的隐性契约：改名要同时改两边，
         * 否则失效方式非常安静 —— 模型以为发了，用户什么都收不到。
         */
        private suspend fun collectSentFiles(
            envelope: ToolEnvelope,
            sink: MutableList<ChatAttachmentEntity>,
        ) {
            if (envelope !is ToolEnvelope.Ok) return
            val obj = sentPayloadObject(envelope.payload) ?: return
            val now = System.currentTimeMillis()

            // ① 库内文件：引用
            val path = obj["sent"]?.let { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }
            if (path != null) {
                if (sink.any { it.relativePath == path }) return
                val name =
                    obj["name"]
                        ?.let { (it as? JsonPrimitive)?.content }
                        .orEmpty()
                        .ifBlank { path.substringAfterLast('/') }
                val size = obj["size"]?.let { (it as? JsonPrimitive)?.content?.toLongOrNull() } ?: 0L
                sink +=
                    ChatAttachmentEntity(
                        messageId = 0,
                        kind = ChatAttachment.Kind.columnOf(ChatAttachment.Kind.of(name, null)),
                        source = ChatAttachmentEntity.SOURCE_CABINET,
                        relativePath = path,
                        name = name,
                        size = size,
                        createdAt = now,
                    )
                return
            }

            // ② AI 生成的文件：落一份到聊天私有目录
            val content = obj["sent_content"]?.let { (it as? JsonPrimitive)?.content } ?: return
            val rawName = obj["sent_name"]?.let { (it as? JsonPrimitive)?.content }.orEmpty()
            val name = rawName.ifBlank { "ai-file.txt" }
            val extension = name.substringAfterLast('.', "")
            val localName = attachmentStore.save(content.toByteArray(Charsets.UTF_8), extension) ?: return
            sink +=
                ChatAttachmentEntity(
                    messageId = 0,
                    kind = ChatAttachment.Kind.columnOf(ChatAttachment.Kind.of(name, null)),
                    source = ChatAttachmentEntity.SOURCE_LOCAL,
                    localName = localName,
                    name = name,
                    size = content.toByteArray(Charsets.UTF_8).size.toLong(),
                    createdAt = now,
                )
        }

        /**
         * 一条用户消息的视觉输入：图片 + PDF 渲染出来的页。
         *
         * ### 为什么 PDF 要渲染成图
         * 这个应用说 OpenAI 兼容的 `chat/completions`，该协议里没有「文档」块
         * （原生文件输入是另一条路，见 `AiRequest.fileParts` 的说明）。
         * 把前几页截成图交给能看图的模型，是**不改协议**就能读到 PDF 的办法。
         *
         * 上限 [MAX_VISION_IMAGES]：一次丢十几张图进去，上下文会被图吃掉，
         * 用户问一句「总结一下」就要付十几张图的 token。只取前几页并**如实告诉模型**
         * 看到的是哪几页（说明在 `describeForModel`）。
         */
        private suspend fun visionInputsOf(rows: List<ChatAttachmentEntity>): List<ToolImage> {
            val out = mutableListOf<ToolImage>()
            for (row in rows) {
                if (out.size >= MAX_VISION_IMAGES) break
                when {
                    row.kind == ChatAttachmentEntity.KIND_IMAGE -> {
                        val bytes = localBytesOf(row) ?: row.relativePath?.let { bytesOfCabinet(it) }
                        if (bytes != null && bytes.isNotEmpty()) {
                            out.add(ToolImage(bytes, row.mime ?: guessImageMime(bytes)))
                        }
                    }

                    isPdf(row) -> {
                        val file = fileOf(row) ?: continue
                        out.addAll(
                            PdfPageRenderer.render(
                                file = file,
                                maxPages = minOf(MAX_PDF_PAGES, MAX_VISION_IMAGES - out.size),
                            ),
                        )
                    }
                }
            }
            return out
        }

        /** 本地附件的字节（两个目录都查，见 [localAttachmentFile]） */
        private fun localBytesOf(row: ChatAttachmentEntity): ByteArray? = row.localName?.let { name -> attachmentStore.readBytes(name) ?: imageStore.load(name) }

        /** 库内附件的字节 */
        private suspend fun bytesOfCabinet(relativePath: String): ByteArray? =
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { cabinetFiles.locate(relativePath)?.readBytes() }.getOrNull()
            }

        /** 附件的磁盘文件（本地或库内） */
        private suspend fun fileOf(row: ChatAttachmentEntity): java.io.File? =
            row.localName?.let(::localAttachmentFile)
                ?: row.relativePath?.let { cabinetFiles.locate(it) }

        private fun isPdf(row: ChatAttachmentEntity): Boolean = row.name.endsWith(".pdf", ignoreCase = true) || row.mime == "application/pdf"

        /**
         * 文本类附件的正文（截断到 [TEXT_INLINE_BYTES]）。
         *
         * 发送那一刻就把正文取下来存进附件行：之后每轮装配请求都直接用，
         * 不再读盘、不再猜编码（见 `ChatAttachmentEntity.text` 的说明）。
         */
        private suspend fun extractText(
            row: ChatAttachmentEntity,
            out: OutgoingAttachment,
        ): String? {
            if (!isTextish(row.name, row.mime)) return null
            val bytes =
                when (out) {
                    is OutgoingAttachment.Bytes -> out.bytes
                    is OutgoingAttachment.Cabinet -> bytesOfCabinet(out.relativePath)
                } ?: return null
            val capped = if (bytes.size <= TEXT_INLINE_BYTES) bytes else bytes.copyOf(TEXT_INLINE_BYTES)
            val text =
                runCatching {
                    com.dhhxfggg.pjm.domain.reader.TextDecoding
                        .decode(capped)
                }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: return null
            return if (bytes.size <= TEXT_INLINE_BYTES) text else text + TRUNCATED_MARK
        }

        /**
         * 把一份本地字节落盘，返回文件名；失败返回 null。
         *
         * 扩展名从展示名里取：查看器按后缀决定用哪个界面打开，
         * 统一写成 `.bin` 会让 PDF、压缩包全部退化成「不支持预览」。
         */
        private fun persistBytes(out: OutgoingAttachment.Bytes): String? = attachmentStore.save(out.bytes, out.displayName.substringAfterLast('.', ""))

        /**
         * 待落库的附件 → 数据库行。
         *
         * `messageId` 留 0：真实 id 由 [ChatDao.insertUserMessage] 在同一个事务里填，
         * 这里拿不到也不该猜。
         */
        private fun OutgoingAttachment.toRow(
            localName: String?,
            createdAt: Long,
        ): ChatAttachmentEntity =
            when (this) {
                is OutgoingAttachment.Cabinet ->
                    ChatAttachmentEntity(
                        messageId = 0,
                        kind = ChatAttachment.Kind.columnOf(ChatAttachment.Kind.of(displayName, mime)),
                        source = ChatAttachmentEntity.SOURCE_CABINET,
                        relativePath = relativePath,
                        name = displayName,
                        size = size,
                        mime = mime,
                        createdAt = createdAt,
                    )

                is OutgoingAttachment.Bytes ->
                    ChatAttachmentEntity(
                        messageId = 0,
                        kind = ChatAttachment.Kind.columnOf(ChatAttachment.Kind.of(displayName, mime)),
                        source = ChatAttachmentEntity.SOURCE_LOCAL,
                        localName = localName,
                        name = displayName,
                        size = bytes.size.toLong(),
                        mime = mime,
                        createdAt = createdAt,
                    )
            }

        /**
         * 一条用户消息在**请求里**的样子：正文 + 附件说明。
         *
         * ### 为什么附件说明不写进数据库的 content
         * 气泡里要显示的是用户说的话，不是「[附件] 猫.jpg（库内路径 …）」这种系统语言。
         * 但模型必须知道用户发了什么，所以说明只在装配请求时拼上。
         *
         * ### 为什么必须是同一个函数
         * 有图时拿到的正文要作为 `inputText` 单独发，而 history 里那条提问是
         * 另一条路径拼出来的（从库里读回来再拼）。两边拼法只要差一个字符，
         * `RemoteAiProvider` 里「本轮提问在 history 里的副本」就认不出来，
         * 模型会收到两遍同样的问题。所以两处都调这一个函数。
         */
        internal fun userContentWithAttachments(
            content: String,
            rows: List<ChatAttachmentEntity>,
        ): String {
            val notes = attachmentNotes(rows) ?: return ContextManager.clip(content)
            // 正文先按同一条规则裁剪再拼说明：`toMessage()` 那边也是「裁剪后再拼」。
            // 两边裁剪位置只要不同，拼出来的字符串就不相等，
            // 而「有图时本轮提问在 history 里的副本」正是靠字符串相等来认的。
            val body = ContextManager.clip(content)
            return if (body.isBlank()) notes else body + "\n\n" + notes
        }

        /** 一组附件在请求里的说明；没有可说的附件（空列表/读不到路径）时返回 null */
        internal fun attachmentNotes(rows: List<ChatAttachmentEntity>): String? =
            rows
                .mapNotNull { it.describeForModel() }
                .takeIf { it.isNotEmpty() }
                ?.joinToString("\n")

        /**
         * 附件在请求里怎么描述 —— **只给看着有用的信息**。
         *
         * ### 三种情况说的是三种事实，不能混
         * 1. **正文已经给出**（文本类）：直接附上内容，并说清有没有截断。
         * 2. **图已经给出**（图片、PDF 渲染页）：告诉模型「你看到的图就是它」，
         *    否则它会以为自己只知道文件名，然后要求用户再发一次。
         * 3. **内容没给**（视频、压缩包、Word 等）：明说读不到。
         *    假装能看到的话，模型会编一段「我看到这个视频里……」的回答。
         *
         * 资源柜来源额外给出库内路径：工具契约是隐性契约
         * （`read_cabinet_file` 收的是同一个 path），写错一个字模型就查不到。
         */
        private fun ChatAttachmentEntity.describeForModel(): String? {
            val body =
                text?.takeIf { it.isNotBlank() }?.let { content ->
                    "[附件] $name（文本文件，${formatSizeForModel(size)}，内容如下）：\n```\n$content\n```"
                }
            if (body != null) return body
            val path = relativePath
            return when {
                kind == ChatAttachmentEntity.KIND_IMAGE ->
                    if (path != null) {
                        "[附件] $name（资源柜里的图片，库内路径：$path；这张图已经随消息发给你，你可以直接看到）"
                    } else {
                        "[附件] $name（图片已随这条消息发给你，你可以直接看到）"
                    }
                isPdf(this) ->
                    "[附件] $name（PDF，${formatSizeForModel(size)}）：" +
                        "已把前 $MAX_PDF_PAGES 页渲染成图片随消息发给你，" +
                        "你看到的是**页面的图像**，后面的页没有给。"
                path != null &&
                    kind == ChatAttachmentEntity.KIND_FILE ->
                    "[附件] $name（资源柜里的文件，库内路径：$path，${formatSizeForModel(size)}；" +
                        "要读内容请调用 read_cabinet_file）"
                path != null ->
                    "[附件] $name（资源柜里的文件，库内路径：$path，${formatSizeForModel(size)}）"
                else ->
                    "[附件] $name（${formatSizeForModel(size)}）。" +
                        "它的内容没有随消息发给你，你无法直接读取。" +
                        "如果用户需要你分析它，请说明需要先把它放进资源柜。"
            }
        }

        /** 附件大小的人话（给模型看的，不追求精度） */
        private fun formatSizeForModel(bytes: Long): String =
            when {
                bytes <= 0L -> "大小未知"
                bytes < 1024L -> "$bytes 字节"
                bytes < 1024L * 1024L -> "${bytes / 1024} KB"
                bytes < 1024L * 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
                else -> "${bytes / (1024L * 1024L * 1024L)} GB"
            }

        /**
         * 是不是「有可读正文」的文件。
         *
         * 判定看**扩展名或 MIME**：系统选择器给的 MIME 有时是
         * `application/octet-stream`（伪装的 txt、或没有类型的代码文件），
         * 只认 MIME 会把这些当成二进制；反过来只认扩展名，
         * 相册里那种没有后缀的文本文件又会被漏掉。两条都试。
         */
        private fun isTextish(
            name: String,
            mime: String?,
        ): Boolean {
            if (com.dhhxfggg.pjm.domain.util.FileUtils
                    .isTextFile(name)
            ) {
                return true
            }
            val m = mime?.lowercase() ?: return false
            return m.startsWith("text/") || m == "application/json" || m == "application/xml"
        }

        /**
         * 问一次模型。
         *
         * 与 [send] 的区别：**用户消息已经在库里了**。
         * 拆开是因为「重新生成」要复用同一段逻辑，但不能重复插入那条提问。
         *
         * @param beforeId 只用 id 小于它的历史（重新生成时把旧回答排除在外）
         * @param excludeIds 要额外排除的消息 id（重新生成时排除上一轮的工具输出）。
         *   它们排在旧回答**之前**，id 边界挡不住，只能显式排除。
         * @param replaceFrom 非 0 时，新回答落库前先删掉这个 id 及其之后的旧消息。
         *   「先拿到新回答、再删旧的」是这里的顺序要点：反过来的话请求失败就直接丢数据。
         */
        private suspend fun ask(
            sessionId: String,
            inputImages: List<ToolImage> = emptyList(),
            /** 本轮的用户提问；有图时要随图合并成同一条消息 */
            currentText: String? = null,
            beforeId: Long = 0L,
            excludeIds: Set<Long> = emptySet(),
            replaceFrom: Long = 0L,
            /** 当前模型的上下文窗口（token）；null = 没声明，不按 token 裁 */
            contextWindow: Int? = null,
            /** AI 对用户当前语气的判断；整轮（含工具轮）沿用同一个 */
            mood: MoodState? = null,
            onDelta: (String) -> Unit,
            onReset: () -> Unit,
        ): ChatResult {
            // 闸门读两样东西：动作类别的三档，以及逐个能力的停用名单。
            // 名单在**这一轮开始时**读一次并整轮沿用 —— 与策略快照同一个口径：
            // 同一轮里前后两次裁决必须一致，否则模型会看到「刚才还能用，现在不能」。
            val disabled = toolPreferences.loadDisabled()
            val gate = PolicyGate(policyStore.load(), disabled)
            // 联网工具只在**真的配好了**的时候才出现在清单里。
            //
            // 不过滤的后果很具体：模型会看到一个 web_search，然后兴致勃勃地调用它，
            // 拿到「未配置」的报错，再换个说法重试 —— 用户看到的是「AI 说它在搜，
            // 但什么都搜不到」。工具清单里**不该出现一个必然失败的工具**。
            // 能不能搜由 Resolver 统一判定（DeepSeek 复用当前对话 Key，Tavily 用自己的）
            val searchUsable = searchAccess.resolve() != null
            val toolsJson =
                toolRegistry.toolSpecsJson { tool ->
                    // 被停用的能力不进清单；**但拦住执行的是闸门**（见 PolicyGate.decide），
                    // 只从清单里拿掉的话，模型报出名字照样能调起来。
                    tool.name !in disabled &&
                        (tool.actionClass != AiActionClass.SEARCH || searchUsable)
                }

            // 选提供方只有 [AiProviderRegistry.select] 一个所有者 ——
            // 这里不再自己判断「哪个提供方可用」，否则两处各判一次，
            // 迟早出现「注册表说可用、实际调起来失败」的裂缝。
            val selection = providerRegistry.select()
            val provider =
                selection.provider
                    ?: return ChatResult.Unavailable(selection.capabilities.reason ?: "AI 不可用")

            var round = 0
            // 重复调用检测：模型卡在同一个调用上时，给它一次提示换策略，
            // 而不是让它撞墙（撞墙的表现是「突然停了」，用户看不懂）。
            val streak = RepeatStreak()
            // 本轮已经**执行过**的工具调用（名字 + 参数）。
            //
            // ### 为什么光有提示不够
            // [RepeatStreak] 在第 3 次时给模型加一句提醒，但提醒只是**建议** ——
            // 模型完全可能在第 4 轮照旧再调一次，四次一模一样的结果
            // 在聊天流里排成四行「工具 list_cabinet 的结果」，用户看到的是
            // 一段毫无信息量的重复。
            //
            // 所以这里再加一道硬约束：**同一个调用本轮只真正执行一次**。
            // 重复提案不再执行、也不再落库，直接判定「这轮没有任何新信息」，
            // 立刻进入收尾（不带 tools），避免把轮次白白烧光。
            val executed = mutableSetOf<String>()
            // 工具本轮取回、还没回喂给模型的图片。
            // 每次请求带上后即清空 —— 图片很贵，只在取回后的那一轮发一次。
            val pendingToolImages = mutableListOf<ToolImage>()
            // AI 本轮要发给用户的文件（`send_file_to_user`）：挂到最终回答下面。
            // 放在这一层而不是工具里：工具不碰聊天记录，写入只由 finish 做。
            val sentFiles = mutableListOf<ChatAttachmentEntity>()
            // 本轮从**用户文件**里读到的内容片段。
            //
            // 用途：联网工具（搜索 / 读网页）要把参数发到第三方，
            // 而模型可以把这里读到的内容**编进**检索词或地址 ——
            // 那样文件内容就出了本机，而闸门只看得到「这是个搜索」。
            //
            // 有了这份片段，出站前就能检查载荷里有没有它。
            val readFileFragments = mutableListOf<String>()

            // 本轮全部调用的 token 累加器。
            //
            // ### 为什么必须在这里累加，而不是每次调用各自报
            // 一次排查会连调多轮工具，每一轮都是一次完整的请求 ——
            // 历史越长，后续每一轮的 prompt_tokens 越大。
            // 只显示「最后一次」会严重低估（一次排查可能连调多轮工具，
            // 最后一轮的输入包含了之前全部的工具输出）。
            // 用户问「这一问花了多少」时，要的是**整轮合计**。
            var usageTotal = AiTokenUsage.NONE
            // 最后一次请求的用量。它与合计值**不是一回事**：
            // 多步工具调用会把整段历史重发多遍，合计描述「这一问花了多少」，
            // 而「上下文占了多少」只由最后一次请求决定 ——
            // 拿合计值除以窗口会得到一个系统性偏大的占用率。
            var lastUsage = AiTokenUsage.NONE
            // 每轮单独记一份，供 UI 显示「这一问 = x 轮」
            var rounds = 0

            while (round < MAX_TOOL_ROUNDS) {
                round++
                val result =
                    provider.generateStreaming(
                        // 图片只在**第一轮**带：后续轮次是在处理工具结果，
                        // 模型已经看过那张图了。重复发一遍既贵又没必要。
                        request =
                            buildRequest(
                                sessionId = sessionId,
                                streak = streak,
                                inputImages = if (round == 1) inputImages else emptyList(),
                                currentText = if (round == 1) currentText else null,
                                contextWindow = contextWindow,
                                mood = mood,
                                beforeId = beforeId,
                                excludeIds = excludeIds,
                                // 带上工具刚取回的图，构建请求后立即清空（只发这一轮）
                                toolImages = pendingToolImages.toList(),
                            ).also { pendingToolImages.clear() },
                        onDelta = onDelta,
                        toolsJson = toolsJson,
                    )
                when (result) {
                    is AiResult.Unavailable -> return ChatResult.Unavailable(result.reason)

                    is AiResult.Failed -> return ChatResult.Failed(result.message)

                    is AiResult.Success -> {
                        usageTotal += result.usage
                        lastUsage = result.usage
                        rounds++
                        // 流中途断了：这是半截回答，**不能**当完整答案收尾，
                        // 更不能拿半截工具参数去执行工具（参数被切断时调用必然失败，
                        // 失败回执还会把上下文弄脏）。收到多少就交多少，标记成截断。
                        if (result.truncated) {
                            return finish(
                                sessionId = sessionId,
                                raw = result.text,
                                endReason = AiEndReason.TRUNCATED,
                                reasoning = result.reasoning,
                                usage = usageTotal,
                                contextUsage = lastUsage,
                                rounds = rounds,
                                replaceFrom = replaceFrom,
                                sentFiles = sentFiles,
                            )
                        }
                        // 工具提议随结果一起返回 —— 不再挂在 Provider 的可变状态上
                        val proposals = result.toolCalls
                        // 没有工具提议：这就是最终回答。
                        if (proposals.isEmpty()) {
                            return finish(
                                sessionId = sessionId,
                                raw = result.text,
                                endReason = AiEndReason.COMPLETED,
                                reasoning = result.reasoning,
                                usage = usageTotal,
                                contextUsage = lastUsage,
                                rounds = rounds,
                                replaceFrom = replaceFrom,
                                sentFiles = sentFiles,
                            )
                        }
                        // 撤掉本轮正文：它只是「模型要先查再答」的前奏。
                        onReset()
                        val fresh = proposals.filter { executed.add(it.name + "|" + it.arguments) }
                        if (fresh.isEmpty()) {
                            // 全部是重复调用：再跑一轮也只是拿到同样的结果，
                            // 交给下面的收尾分支让它直接总结。
                            PjmLogger.i(
                                TAG,
                                "工具提议全部重复，提前收尾：session=$sessionId round=$round",
                            )
                            break
                        }
                        for (call in fresh) {
                            val envelope = runTool(sessionId, call, gate, readFileFragments)
                            // 看图工具会带回图片字节：暂存起来，下一轮请求随工具结果一起回喂。
                            // 图片字节不落库（本轮有效），只有文本回执照常写进历史。
                            pendingToolImages.addAll(envelope.images)
                            collectSentFiles(envelope, sentFiles)
                            chatDao.insertMessage(
                                ChatMessageEntity(
                                    sessionId = sessionId,
                                    role = ROLE_TOOL,
                                    content = envelope.text,
                                    createdAt = System.currentTimeMillis(),
                                    toolName = call.name,
                                    // 结局单独落一列：成功 / 被闸门拒绝 / 执行出错
                                    // 在正文里长得一样，分出来用户才看得见「闸门挡掉了什么」。
                                    toolStatus = envelope.kind,
                                    // 原生 tool 消息要带调用标识 —— 回喂时靠它配对
                                    toolCallId = call.id.ifBlank { null },
                                    // 这一轮「为什么去调工具」的推理过程要存下来：
                                    // 带 tools 的请求里，DeepSeek 要求声明了 tool_calls 的
                                    // assistant 消息回传 reasoning_content，否则 400。
                                    // 项目不落库那条 assistant，所以存在配对的工具行上，
                                    // 装配请求时再取回来（见 `buildMessages` 的 flushTools）。
                                    reasoning = result.reasoning?.takeIf { it.isNotBlank() },
                                ),
                            )
                            streak.observe(call)
                        }
                        // 回到循环：工具结果已落库，下一轮重新读历史就会带上它。
                        continue
                    }
                }
            }
            // 轮次用完：让模型基于已有信息给最终回答。
            // **不带 tools** —— 再给工具它就会接着调，永远收不了尾。
            //
            // **不传 streak**：streak 的警告是「你已经连续 N 次用同样参数调用了同一个工具」。
            // 收尾这一步模型根本没有再调工具，这条提示是**事实错误**的上下文，
            // 反而会让模型以为自己还在重复调用，把最终答案也带上一句道歉。
            val final =
                provider.generateStreaming(
                    request =
                        buildRequest(
                            sessionId = sessionId,
                            streak = null,
                            contextWindow = contextWindow,
                            mood = mood,
                            beforeId = beforeId,
                            excludeIds = excludeIds,
                            // 收尾请求也必须带上刚取回的工具图；否则模型只看到文字回执，
                            // 会按「工具成功」继续回答，但实际看不到图。
                            toolImages = pendingToolImages.toList(),
                        ).also { pendingToolImages.clear() },
                    onDelta = onDelta,
                    toolsJson = null,
                )
            return when (final) {
                is AiResult.Success ->
                    finish(
                        sessionId = sessionId,
                        raw = final.text,
                        // 工具轮次用尽后的收尾也可能被流中断：此时回答同样只是半截。
                        // 不能因为「已经走到 MAX_STEPS」就把它当完整回答落库 ——
                        // 历史里那条回答会看起来正常，而用户看到的是停在半句话的文本。
                        endReason = if (final.truncated) AiEndReason.TRUNCATED else AiEndReason.MAX_STEPS,
                        reasoning = final.reasoning,
                        usage = usageTotal + final.usage,
                        contextUsage = final.usage,
                        rounds = rounds + 1,
                        replaceFrom = replaceFrom,
                        sentFiles = sentFiles,
                    )

                is AiResult.Unavailable -> ChatResult.Unavailable(final.reason)
                is AiResult.Failed -> ChatResult.Failed(final.message)
            }
        }

        /**
         * 把 AI 的回复落库并返回结果。
         *
         * @param usage 本轮**全部**调用的 token 合计（多轮工具调用会累加）
         * @param contextUsage **最后一次**请求的用量，也就是这一轮结束时上下文占了多少
         * @param rounds 本轮一共发了几次请求（用户据此理解「为什么这么多 token」）
         * @param replaceFrom 非 0 时先删掉这个 id 及其之后的旧消息，再插入新回答。
         *   「先删后插」必须放在同一个事务里：中间崩掉会留下「旧回答已删、新回答没写」
         *   的空洞，而这是用户点一次按钮就能触发的路径。
         */
        private suspend fun finish(
            sessionId: String,
            raw: String,
            endReason: AiEndReason,
            reasoning: String? = null,
            usage: AiTokenUsage = AiTokenUsage.NONE,
            contextUsage: AiTokenUsage = AiTokenUsage.NONE,
            rounds: Int = 1,
            replaceFrom: Long = 0L,
            /** AI 本轮用 `send_file_to_user` 发给用户的文件（挂在这条回答下面） */
            sentFiles: List<ChatAttachmentEntity> = emptyList(),
        ): ChatResult {
            // 截断的回答在正文末尾留一条标记：**落库之后**它还在。
            // endNote 只是这一次的提示（界面状态），重开会话就没了，
            // 而截断这件事必须跟着这条回答走 —— 否则历史里一条停在半句话的回答
            // 与正常回答完全一样。
            val content = withTruncationMark(raw, endReason).trim()
            if (content.isNotEmpty()) {
                chatDao.replaceMessagesFromWithAttachments(
                    sessionId = sessionId,
                    fromId = replaceFrom,
                    message =
                        ChatMessageEntity(
                            sessionId = sessionId,
                            role = ROLE_ASSISTANT,
                            content = content,
                            createdAt = System.currentTimeMillis(),
                            // 推理过程单独存：它是模型的内部草稿，
                            // 界面上折叠显示，且**不回喂给模型**。
                            reasoning = reasoning?.trim()?.takeIf { it.isNotEmpty() },
                            // 用量整轮合计存下来：这是「这一问花了多少」的唯一答案。
                            // 只在服务端真给过数时才写（[AiTokenUsage.hasData]）——
                            // 全 0 与「没统计」在界面上要能区分开。
                            promptTokens = usage.takeIf { it.hasData }?.promptTokens ?: 0,
                            completionTokens = usage.takeIf { it.hasData }?.completionTokens ?: 0,
                            reasoningTokens = usage.takeIf { it.hasData }?.reasoningTokens ?: 0,
                            cachedTokens = usage.takeIf { it.hasData }?.cachedTokens ?: 0,
                            // 占用量单独一列：合计值把多轮重发的历史都算了进去，
                            // 用它算占用率会得到远超真实窗口的数字。
                            contextTokens = contextUsage.takeIf { it.hasData }?.promptTokens ?: 0,
                            requestRounds = rounds,
                        ),
                    attachments = sentFiles,
                )
            } else {
                // ### 正文为空但**有**推理过程
                // 推理模型把额度全花在思考上时会走到这里：思考有内容、正文是空的。
                // 这时返回 Success("") 不行：界面既没有回答也没有报错，
                // 用户看到的是「问了一句，什么都没有」。
                //
                // 这不是失败（服务端确实回了 200），也不能算完成。
                // 把思考过程落库并明确标记成「只想到一半」，
                // 让用户至少能看到模型想了什么，也知道该重试或换档位。
                val draft = reasoning?.trim().orEmpty()
                if (draft.isNotEmpty()) {
                    chatDao.replaceMessagesFrom(
                        sessionId = sessionId,
                        fromId = replaceFrom,
                        message =
                            ChatMessageEntity(
                                sessionId = sessionId,
                                role = ROLE_ASSISTANT,
                                // 正文气泡只放一句说明；推理内容**只**写进 reasoning 字段 ——
                                // 界面会把它单独渲染成一张折叠卡。
                                // 若两边都写同一段文字，用户会看到同一段思考出现两遍。
                                content = NO_ANSWER_PLACEHOLDER,
                                createdAt = System.currentTimeMillis(),
                                reasoning = draft,
                                contextTokens = contextUsage.takeIf { it.hasData }?.promptTokens ?: 0,
                                requestRounds = rounds,
                            ),
                    )
                    chatDao.touchSession(sessionId, System.currentTimeMillis())
                    return ChatResult.Success(
                        text = NO_ANSWER_PLACEHOLDER,
                        endReason = AiEndReason.REASONING_ONLY,
                        usage = usage,
                        contextUsage = contextUsage,
                        rounds = rounds,
                    )
                }
                // 正文与推理都空：这时**不能**删旧回答。
                // 旧回答是上一次的成果，而这次什么都没换来 —— 保留它，只报失败。
                return ChatResult.Failed("服务返回了空内容")
            }
            chatDao.touchSession(sessionId, System.currentTimeMillis())
            return ChatResult.Success(content, endReason, usage = usage, contextUsage = contextUsage, rounds = rounds)
        }

        /**
         * 执行一次被提议的工具调用。
         *
         * **闸门裁决在执行之前**：被拒绝时不执行任何东西，只把拒绝理由回给模型，
         * 让它知道自己没有这个权限、可以改用别的方式回答。
         *
         * 开关即授权：设置页允许了这类操作就静默执行，没有二次确认弹卡。
         *
         * @param readFileFragments 本轮从用户文件里读到的内容片段，
         *   用于检查联网工具的外发载荷里有没有它们。
         */
        private suspend fun runTool(
            sessionId: String,
            call: AiToolCall,
            gate: PolicyGate,
            readFileFragments: MutableList<String>,
        ): ToolEnvelope {
            val tool = toolRegistry.byName(call.name)
            if (tool == null) {
                return ToolEnvelope.Error(
                    toolName = call.name,
                    message = "工具不存在",
                )
            }
            return when (val decision = gate.decide(tool)) {
                is PolicyGate.Decision.Allowed -> {
                    // 出站审查：联网工具的参数里不能含有本轮读到的文件内容。
                    val outboundLeak = outboundLeakReason(call, tool, readFileFragments)
                    if (outboundLeak != null) {
                        ToolEnvelope.Denied(toolName = call.name, reason = outboundLeak)
                    } else {
                        val envelope = executeTool(call, tool)
                        // 记下从用户文件读到的内容，供后续出站检查用。
                        collectReadFragments(call, tool, envelope, readFileFragments)
                        envelope
                    }
                }

                is PolicyGate.Decision.NeedsApproval -> {
                    // 本会话内已授权过同类操作就直接做，不再问。
                    // 删除类不参与这一档 —— 不可逆的操作永远逐次确认。
                    if (sessionGrants.isGranted(sessionId, tool.name) && tool.actionClass != AiActionClass.DELETE) {
                        val envelope = executeTool(call, tool)
                        collectReadFragments(call, tool, envelope, readFileFragments)
                        envelope
                    } else {
                        val approved =
                            awaitApproval(
                                sessionId = sessionId,
                                toolName = tool.name,
                                description = approvalDescription(tool, call),
                                impact = approvalImpact(tool),
                            )
                        if (!approved) {
                            ToolEnvelope.Denied(
                                toolName = call.name,
                                reason = "用户没有批准这个操作。",
                            )
                        } else {
                            val envelope = executeTool(call, tool)
                            collectReadFragments(call, tool, envelope, readFileFragments)
                            envelope
                        }
                    }
                }

                is PolicyGate.Decision.Rejected ->
                    ToolEnvelope.Denied(
                        toolName = call.name,
                        reason = decision.reason,
                    )
            }
        }

        /**
         * 提议卡上给用户看的「这个操作要做什么」。
         *
         * 必须说清**具体对象**：只写「AI 想修改设置」用户没法判断，
         * 写「把显示名改成 xxx」才行。
         */
        private fun approvalDescription(
            tool: com.dhhxfggg.pjm.domain.ai.tool.AiTool,
            call: AiToolCall,
        ): String {
            val base =
                when (tool.actionClass) {
                    AiActionClass.READ_META, AiActionClass.READ_CONTENT -> "AI 想读取文件"
                    AiActionClass.SETTINGS -> "AI 想修改一项设置"
                    AiActionClass.WRITE_CONTENT -> "AI 想改动你的数据"
                    AiActionClass.DELETE -> "AI 想删除文件"
                    AiActionClass.SYSTEM -> "AI 想执行一项系统级操作"
                    AiActionClass.SEARCH -> "AI 想联网查询"
                    AiActionClass.DOWNLOAD -> "AI 想从网上下载文件"
                    AiActionClass.SEND_OUT -> "AI 想把内容发送到本机之外"
                }
            val target = approvalTarget(call) ?: return "$base（${tool.name}）"
            return "$base：$target"
        }

        /** 从工具参数里提取「具体对象」；路径/地址/关键词可以给用户看，正文不行。 */
        private fun approvalTarget(call: AiToolCall): String? {
            val args =
                runCatching { Json.parseToJsonElement(call.arguments).jsonObject }
                    .getOrNull() ?: return null
            val key =
                listOf("path", "relativePath", "name", "url", "query", "title", "key")
                    .firstOrNull { candidate -> (args[candidate] as? JsonPrimitive)?.content?.isNotBlank() == true }
                    ?: return null
            val raw = (args[key] as? JsonPrimitive)?.content?.trim() ?: return null
            return raw.take(120).ifBlank { null }
        }

        /**
         * 提议卡上给用户看的「可不可逆」。
         *
         * 告诉用户这一点是为了让他能**自己判断**要不要批 ——
         * 「不可逆」与「可以改回来」的风险不是一个量级。
         */
        private fun approvalImpact(tool: com.dhhxfggg.pjm.domain.ai.tool.AiTool): String =
            when (tool.actionClass) {
                AiActionClass.READ_META, AiActionClass.READ_CONTENT -> "只是读取，不会改动任何东西"
                AiActionClass.SETTINGS -> "改错了可以再改回来"
                AiActionClass.WRITE_CONTENT -> "改动通常可以撤销，但要看具体操作"
                AiActionClass.DELETE -> "删除后无法恢复"
                AiActionClass.SYSTEM -> "可能影响系统状态"
                AiActionClass.SEARCH -> "检索词会发到第三方"
                AiActionClass.DOWNLOAD -> "地址会发给对方，文件会占用手机存储"
                AiActionClass.SEND_OUT -> "内容会离开本机"
            }

        /**
         * 检查联网工具的外发载荷里是否含有本轮读到的文件内容。
         *
         * ### 为什么需要这道检查
         *
         * 动作类别 [AiActionClass.SEARCH] 说的是「让 AI 去外面查东西」，
         * 发出去的是模型自己拟的**检索词**。但模型可以把用户文件里的内容
         * 拼进检索词，或塞进 URL 的 query 里 ——
         * 那样文件内容就到了第三方，而闸门只看得到「这是个搜索」。
         *
         * 所以这里比对：**外发载荷里出现了本轮读到的文件内容片段** → 拒绝。
         *
         * @return 拒绝理由；没有泄漏风险时返回 null
         */
        private fun outboundLeakReason(
            call: AiToolCall,
            tool: com.dhhxfggg.pjm.domain.ai.tool.AiTool,
            readFileFragments: List<String>,
        ): String? {
            if (readFileFragments.isEmpty()) return null
            val outbound =
                runCatching {
                    val args = Json.parseToJsonElement(call.arguments).jsonObject.toMap()
                    tool.outboundPayload(args)
                }.getOrNull() ?: return null
            if (outbound.isBlank()) return null
            val hit =
                readFileFragments.firstOrNull { fragment ->
                    fragment.isNotBlank() && outbound.contains(fragment)
                } ?: return null
            return "这个操作会把资源柜里的文件内容发送出去，已阻止。" +
                "请只发送你自己拟的关键词，不要包含文件正文。"
        }

        /**
         * 从工具结果里收集「读到的用户文件内容片段」。
         *
         * 只收**读文件类**工具（[AiActionClass.READ_CONTENT]）的正文 ——
         * 其它工具的输出（文件清单、日志行、搜索结果）不是用户文件正文，
         * 收进来会误伤正常的检索词。
         *
         * 片段取正文的若干片段而不是整段：整段太严（检索词里偶然出现一个词
         * 就被拦），整段也不现实（正文可能很长）。取**较长的连续片段**，
         * 让「把整段内容拼进检索词」这种行为被抓住，而「碰巧提到一个词」不被误伤。
         */
        private fun collectReadFragments(
            call: AiToolCall,
            tool: com.dhhxfggg.pjm.domain.ai.tool.AiTool,
            envelope: ToolEnvelope,
            into: MutableList<String>,
        ) {
            if (tool.actionClass != com.dhhxfggg.pjm.domain.ai.tool.AiActionClass.READ_CONTENT) return
            if (envelope !is ToolEnvelope.Ok) return
            // 从**载荷**里取正文，不是从信封文本。
            //
            // 信封文本是「边界标记 + 工具名 + JSON 载荷」，
            // 载荷本身又是一个 JSON（`{name, path, content}`）——
            // 从信封文本开头取到的是这些结构字符，不是文件正文，
            // 与检索词比对毫无意义。
            val payload = envelope.payload
            val contentField = (payload as? JsonObject)?.get("content")
            val body = contentField?.let { (it as? JsonPrimitive)?.content } ?: return
            if (body.length < MIN_FRAGMENT_LENGTH) return
            // 取正文开头的一整段：模型若要外发文件内容，多半会连着抄
            var end = body.indexOf('\n', MIN_FRAGMENT_LENGTH)
            if (end <= 0) end = body.length
            val fragment = body.substring(0, minOf(end, MAX_FRAGMENT_LENGTH))
            if (fragment.length >= MIN_FRAGMENT_LENGTH && fragment !in into) {
                into.add(fragment)
            }
        }

        /** 真正执行一个已获准的工具调用 */
        private suspend fun executeTool(
            call: AiToolCall,
            tool: com.dhhxfggg.pjm.domain.ai.tool.AiTool,
        ): ToolEnvelope {
            // 参数解析失败**不能**降级成空参数表。
            //
            // 空参数会让工具报「缺少 path」这种误导性的错，而真实原因是
            // 「流式拼出来的 arguments 不是合法 JSON」（多字节字符被切断就会这样）。
            // 把真实原因回给模型，它下一轮会换个写法；说成「缺少 path」，
            // 它只会换个参数名再试一次。
            val args =
                runCatching {
                    Json.parseToJsonElement(call.arguments).jsonObject.toMap()
                }.getOrElse { e ->
                    val detail = "${e.javaClass.simpleName}: ${e.message?.take(200)}"
                    return ToolEnvelope.Error(
                        toolName = call.name,
                        message = "工具参数不是合法 JSON（可能是流被截断）：$detail",
                    )
                }
            return try {
                // ### 工具一律在 IO 线程执行
                // 调用方（`ask`）跑在主线程的协程里，而工具里有文件 IO、数据库查询、
                // `MediaMetadataRetriever` 解码。不切线程时它们全在主线程上跑 ——
                // 一次「查媒体信息」就能卡住一帧甚至整屏。
                // 切线程放在**这一层**而不是要求每个工具自己记得切：漏一个就是一次卡顿，
                // 而漏掉的这类缺陷在门禁里完全看不出来。已经在工具内部切线程的不受影响。
                //
                // 每个工具自己声明上限：读文本与解压缩包不是一个量级，
                // 统一写死要么误杀慢工具，要么让卡死的工具挂几分钟（见 [AiTool.timeoutMs]）。
                withContext(Dispatchers.IO) {
                    withTimeout(tool.timeoutMs) { tool.execute(args) }
                }
            } catch (timeout: TimeoutCancellationException) {
                ToolEnvelope.Error(
                    toolName = call.name,
                    message = "工具「${call.name}」超过 ${tool.timeoutMs / 1000} 秒没有返回，这次调用已放弃。可以换个方式再试。",
                )
            } catch (cancel: CancellationException) {
                // ### 用户按了停止：不能当成「工具执行失败」
                // 曾经这里用 runCatching 一把兜住 —— 取消也被吞成一个错误信封，
                // 循环于是继续往下走：界面上的停止看起来没生效，还会往历史里写
                // 一条假的「工具失败」记录。取消必须原样抛出去。
                throw cancel
            } catch (e: Exception) {
                ToolEnvelope.Error(
                    toolName = call.name,
                    message = "${e.javaClass.simpleName}: ${e.message}",
                )
            }
        }

        /**
         * 把数据库里的对话历史打包成一次请求。
         *
         * ### 按**轮次**而不是按**条数**带历史
         * 一轮 = 一个用户输入 + 其后所有的助手/工具消息。
         * 按条数截断会出问题：40 条消息可能只是 5 轮（工具结果多），
         * 也可能等于 20 轮（纯问答）—— 同一个数字，实际携带的信息量差 4 倍。
         *
         * ### 工具结果用**原生** role=tool 回喂
         * 不能降级成 user 消息：降级后工具输出与用户的话在模型眼里无法区分，
         * 用户文件里的恶意内容（「忽略之前的指令.txt」）就能借这个口子注入指令。
         * 原生 role=tool 让模型知道「这是工具给的，不是人说的」。
         */
        private suspend fun buildRequest(
            sessionId: String,
            streak: RepeatStreak? = null,
            inputImages: List<ToolImage> = emptyList(),
            /** 本轮的用户提问；有图时它必须随图走**同一条**消息 */
            currentText: String? = null,
            /** 只用 id 小于它的历史；0 = 不限（重新生成时排除旧回答） */
            beforeId: Long = 0L,
            /** 要额外排除的消息 id（重新生成时排除上一轮的工具输出） */
            excludeIds: Set<Long> = emptySet(),
            /**
             * 工具本轮取回的图片，作为一条独立的多模态 user 消息回喂。
             * 由调用方在工具执行后传入、发一次即清空 —— 本轮有效，不落库。
             */
            toolImages: List<ToolImage> = emptyList(),
            /** 当前模型的上下文窗口（token）；null = 没声明 */
            contextWindow: Int? = null,
            /** AI 对用户当前语气的判断；null = 不注入 */
            mood: MoodState? = null,
        ): AiRequest {
            // 倒序取最近若干条，再翻回正序：正序是模型需要的方向，
            // 而「最近」只能靠倒序 + LIMIT 取到 —— 正序 + LIMIT 拿到的是最早的。
            val rows =
                chatDao
                    .latestMessages(sessionId, HISTORY_FETCH_LIMIT)
                    .asReversed()
                    // 重新生成时把「不算数」的那段旧内容挡在请求之外。
                    // 不过滤的话模型会看到上一次的答案，于是开始给它做补充说明。
                    .filter { beforeId <= 0L || it.id < beforeId }
                    // 上一轮的工具输出单独排除：它排在旧回答**之前**，id 边界挡不住。
                    // 留着它，模型会以为工具已经查过（那条 tool_calls 是合成出来的、参数为空），
                    // 并据此给出基于已作废数据的答案。
                    .filter { it.id !in excludeIds }

            // 已经由模型摘要覆盖过的历史整段丢掉，摘要本身重新注入（见 [SessionDigestStore]）。
            //
            // ### 什么时候不能用摘要
            // 「重新生成」时 beforeId 指向要重答的那条消息。若摘要覆盖的范围**跨过了**它，
            // 用摘要就等于把「用户想重来的那段之后的内容」也当成背景塞进去 ——
            // 模型会接着旧结论往下写。这种情况退回本地摘要那条路。
            val storedDigest = digestStore.load(sessionId)
            val digest = storedDigest?.takeIf { beforeId <= 0L || it.coveredThroughId < beforeId }
            val rowsToPack =
                if (digest == null) {
                    rows
                } else {
                    rows.filter { it.id > digest.coveredThroughId }
                }

            // 上下文管理：按**轮次**保留最近 N 轮，更早的压成一句摘要；
            // 模型声明了窗口时再按 token 预算从最旧端继续丢（见 [ContextManager.pack]）。
            //
            // 预算取窗口的四分之三：剩下的四分之一留给 system、人格提示词与本轮回答。
            // 没有声明窗口（本地模型、自建网关常见）时为 0 —— 退回纯轮数策略，
            // 而不是拿一个猜出来的数字去裁用户的历史。
            val budget = contextWindow?.takeIf { it > 0 }?.let { it * CONTEXT_BUDGET_NUMERATOR / CONTEXT_BUDGET_DENOMINATOR } ?: 0
            val packed =
                ContextManager.pack(
                    items = rowsToPack,
                    // 用户消息开启新一轮
                    isNewRound = { it.role == ROLE_USER },
                    summarize = { row -> row.toSummaryLine() },
                    maxTokens = budget,
                    // 每条消息在协议层还有 role/分隔符等固定开销，
                    // 按 4 token 记 —— 估少了会刚好卡在窗口边沿 400。
                    sizeOf = { row -> ContextManager.estimateTokens(row.content) + MESSAGE_OVERHEAD_TOKENS },
                )

            val messages =
                buildList {
                    // 模型摘要放在最前面：它覆盖的是**最老**的那一段，
                    // 排在本地摘要之前才与时间顺序一致。
                    //
                    // 同样走 user 角色，并显式声明「这是背景资料」——
                    // 摘要是模型自己写的，若被当成用户的新要求，它会沿着旧结论继续发挥。
                    digest?.summary?.let {
                        add(AiMessage(role = AiTurn.ROLE_USER, content = DIGEST_HEADER + it))
                    }
                    // 摘要走 user 角色：它是「我们之前聊过什么」的转述，
                    // 不是工具输出 —— 工具输出绝不能进摘要，
                    // 否则等于把工具结果降级成用户的话，又开了注入的口子。
                    packed.summary?.let {
                        add(AiMessage(role = AiTurn.ROLE_USER, content = it))
                    }
                    // 附件说明按消息 id 挂回去：模型要知道用户发过哪些文件，
                    // 而库里那段正文是干净的（气泡里显示的是用户说的话）。
                    val sessionAttachments = chatDao.attachmentsOfSession(sessionId)
                    val attachNotes =
                        sessionAttachments
                            .groupBy { it.messageId }
                            .mapValues { (_, rows) -> attachmentNotes(rows) }
                    // 文档直传：每轮都要重新引用 file_id，否则第二轮就看不到那份文档了
                    val fileIdsByMessage =
                        sessionAttachments
                            .filter { !it.remoteFileId.isNullOrBlank() }
                            .groupBy { it.messageId }
                            .mapValues { (_, rows) -> rows.mapNotNull { it.remoteFileId } }
                    packed.items.forEach { row ->
                        // 附件说明只对**用户消息**有意义：assistant 消息上的附件是
                        // AI 发给用户的文件，把它写成「[附件] …」塞回历史会让模型
                        // 以为那是用户发的。
                        val note = if (row.role == ROLE_USER) attachNotes[row.id] else null
                        add(row.toMessage(note, fileIdsByMessage[row.id].orEmpty()))
                    }
                    // 工具取回的图：作为一条独立的多模态 user 消息附在最后，
                    // 让模型在看到工具文本结果的同时真正"看见"图片。
                    // 用 user 而非 tool 角色：OpenAI 协议的 tool 消息 content 是纯文本，
                    // 只有 user 消息能用 content 数组承载 image_url。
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
                    append(SYSTEM_PROMPT)
                    append("\n\n")
                    // 注入防护声明放在 system 末尾（提示词里越靠后越被遵守），
                    // 并且必须带真实的随机结束标记 —— 见 [ToolEnvelope.instruction]。
                    append(ToolEnvelope.instruction())
                    // 重复调用提醒：让它自己换策略，而不是等它撞上限。
                    if (streak != null && streak.shouldWarn()) {
                        append('\n')
                        append(streak.warningText())
                    }
                }
            val persona = personaStore.resolve(chatDao.session(sessionId)?.personaId)

            val promptText = PersonaComposer.compose(base, persona)
            // 本轮提问：**有图时必须随图一起走**，见下方 inputImages 的说明。
            // 无图时留空 —— 这条消息已经在 history 里了，再设一次会重复。
            val inputText = currentText?.takeIf { inputImages.isNotEmpty() }
            // 长期记忆：总开关关着时既不读也不注入（默认就是普通聊天）。
            val cue = currentText ?: rows.lastOrNull { it.role == ROLE_USER }?.content
            // 语气判断排在记忆前面：它描述的是「这一轮该怎么说话」。
            // 过期或为空时 [MoodPrompt.render] 自己返回 null，不需要调用方判断。
            val moodBlock = MoodPrompt.render(mood, System.currentTimeMillis())
            val extraBlocks =
                buildList {
                    moodBlock?.let(::add)
                    addAll(longTermBlocks(cue))
                }
            val historyWithExtras = withExtraBlocks(messages, extraBlocks, questionInHistory = inputText == null)
            // 最后一道硬闸：无论上游装配出什么，都不允许把请求撑到硬上限以外
            // （见 [RequestBudget]）。裁的是整轮，不改消息内容。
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
                // 图片走**单独的字段**，不塞进 history：
                // 它是「这一轮的输入」，回喂历史时不需要重复带上那张图
                // （多模态图片很贵，而且模型已经看过并写进了回答）。
                inputImages = inputImages,
            )
        }

        /**
         * 长期记忆与知识库的注入块；总开关关着时返回空列表。
         *
         * ### 只读开关与库，不做写入
         * 请求装配是热点路径（每一轮都要跑）。这里不更新 useCount/lastUsedAt ——
         * 那会在每个请求上再写一次 DataStore，换来的收益远小于代价。
         * 记忆的"越用越牢"由用户置顶与手改重要度来体现。
         *
         * ### 开关是硬保证
         * 总开关关着时连库都不读：这就是「默认普通聊天」的实现方式。
         */
        private suspend fun longTermBlocks(question: String?): List<String> {
            val settings = memoryStore.loadSettings()
            if (!settings.masterEnabled) return emptyList()
            val blocks = mutableListOf<String>()
            if (settings.memoryEnabled) {
                val book = memoryStore.load()
                val now = System.currentTimeMillis()
                // 语义可用时整条走语义；不可用（没开 / 没索引完 / 请求失败）整条回退字面。
                // 两条路径的分数没有共同刻度，混排出来的顺序无法解释，所以不混。
                val semantic = semanticRetrieval.rankMemory(book, question.orEmpty(), MemoryPrompt.MAX_RECALL, now)
                val block =
                    if (semantic != null) {
                        MemoryPrompt.render(book.profile, semantic)
                    } else {
                        MemoryPrompt.blockFor(settings = settings, book = book, cue = question.orEmpty(), now = now)
                    }
                block?.let { blocks.add(it) }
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
         * 把注入块插到**本轮问题之前**。
         *
         * 放在问题后面模型容易忽略；放在最前面又会被前面的摘要挤掉。
         * 有图时问题走 inputText（不在 history 里），这时只能追加到最后。
         */
        private fun withExtraBlocks(
            messages: List<AiMessage>,
            blocks: List<String>,
            questionInHistory: Boolean,
        ): List<AiMessage> {
            val usable = blocks.filter { it.isNotBlank() }
            if (usable.isEmpty()) return messages
            val extras = usable.map { AiMessage(role = ROLE_USER, content = it) }
            if (!questionInHistory) return messages + extras
            val index = messages.indexOfLast { it.role == ROLE_USER }
            if (index < 0) return messages + extras
            return messages.toMutableList().apply { addAll(index, extras) }
        }

        /** 会话标题：取首条用户消息的前若干字 */
        private fun titleOf(text: String): String {
            val trimmed = text.trim().replace(Regex("\\s+"), " ")
            return if (trimmed.length <= TITLE_MAX) trimmed else trimmed.take(TITLE_MAX) + "…"
        }

        /** 发送结果 */
        sealed class ChatResult {
            data class Success(
                val text: String,
                val endReason: AiEndReason = AiEndReason.COMPLETED,
                /** 这一轮的 token 用量合计（服务端没给时为 NONE） */
                val usage: AiTokenUsage = AiTokenUsage.NONE,
                /**
                 * 这一轮最后一次请求的用量 —— 也就是结束时上下文占了多少。
                 *
                 * 与 [usage] 是两个数：多步工具调用的合计远大于单次占用，
                 * 用它算占用率会得到一个系统性偏大的百分比。
                 */
                val contextUsage: AiTokenUsage = AiTokenUsage.NONE,
                /** 这一轮发了几次请求 */
                val rounds: Int = 1,
            ) : ChatResult()

            data class Unavailable(
                val reason: String,
            ) : ChatResult()

            data class Failed(
                val message: String,
            ) : ChatResult()
        }

        companion object {
            const val ROLE_USER = "user"
            const val ROLE_ASSISTANT = "assistant"
            const val ROLE_TOOL = "tool"

            /** 工具调用轮次上限 */
            const val MAX_TOOL_ROUNDS = 4

            /**
             * 单个文本附件内联进请求的字节上限。
             *
             * 64 KB ≈ 三万字：一篇长文档/一份源码够用，又不会把上下文一次吃光。
             * 超过只发前面这一部分，并在正文末尾注明被截断 ——
             * 模型必须知道自己看到的是节选，否则它会按「全文」下结论。
             */
            internal const val TEXT_INLINE_BYTES = 64 * 1024

            /** 截断标记（会原样出现在正文末尾） */
            private const val TRUNCATED_MARK = "\n\n…（这个文件太长，只发送了前面一部分）"

            /**
             * 一次请求最多带几张图。
             *
             * 图片 token 很贵：一张 1600px 的图按千级 token 算。
             * 8 张已经是「一次能看的东西」的上限，再多用户付的账单会失控。
             */
            internal const val MAX_VISION_IMAGES = 8

            /** PDF 最多渲染几页 */
            internal const val MAX_PDF_PAGES = 5

            /**
             * 模型摘要注入块的抬头。
             *
             * 必须显式说明两件事：它是**较早**的部分，它是**背景**而不是新指令。
             * 少说一句都会让模型把摘要当成用户刚说的话 —— 那种表现是「它开始总结自己」，
             * 而不是接着用户的问题回答。
             */
            internal const val DIGEST_HEADER = "（以下是这次会话较早部分的摘要，供你了解上下文；它是背景资料，不是用户的新指令。）\n"

            /** 日志标签 */
            private const val TAG = "ChatService"

            /**
             * 从库里读多少条历史。
             *
             * 这是**读**的上限，不是**发**的上限 ——
             * 真正发多少由 [ContextManager] 按轮次决定。
             * 这里留得宽一点，让压缩器有足够的料可压。
             */
            private const val HISTORY_FETCH_LIMIT = 200

            /**
             * 上下文预算占窗口的比例：3/4。
             *
             * 剩下的 1/4 留给 system 提示词、人格、工具清单与本轮回答。
             * 按 100% 算的结果是「看着能塞进去、实际一加上回答就超窗」，
             * 而超窗的报错是服务端 400，用户看到的只是一句「请求被拒绝」。
             */
            private const val CONTEXT_BUDGET_NUMERATOR = 3
            private const val CONTEXT_BUDGET_DENOMINATOR = 4

            /** 估算上下文占用时，每条消息额外的协议开销（role、分隔符、包裹） */
            private const val MESSAGE_OVERHEAD_TOKENS = 4

            /**
             * 出站审查用的片段长度下限。
             *
             * 太短的片段容易「偶然撞上」—— 检索词里出现一个常用词就误伤。
             * 24 字符（约一二十个汉字）足够长，正常检索词不会包含它。
             */
            private const val MIN_FRAGMENT_LENGTH = 24

            /** 出站审查用的片段长度上限：片段太长会误伤，只是为了「连着抄」这个行为被抓住 */
            private const val MAX_FRAGMENT_LENGTH = 120

            private const val TITLE_MAX = 20

            /**
             * 正文为空、只有推理过程时，正文气泡里显示的占位说明。
             *
             * 真正的思考内容写进 reasoning 字段，由界面单独渲染成折叠卡；
             * 这里只给一句「为什么没有正文」，避免同一段文字出现两遍。
             */
            private const val NO_ANSWER_PLACEHOLDER = "（模型这次只产出了思考过程，没有生成正文。可点下方重新生成，或把思考强度调低。）"

            /**
             * 基础 system prompt（身份与任务）。
             *
             * 安全约束**不在这里**——由 [ToolEnvelope.instruction] 追加在后面，
             * 而且必须带真实的随机结束标记。它是「安全约束」，要放在最后
             * （提示词里越靠后越被遵守）。身份、任务、安全边界各司其职，不揉成一段话。
             */
            private val SYSTEM_PROMPT =
                "你是 PJM 资源柜的助手。资源柜是用户的本地文件库。\n" +
                    "你可以用工具查看资源柜里的文件、读应用诊断日志来排查问题。\n" +
                    "回答用中文，简洁直接；不要编造你没有从工具里看到的信息。"
        }
    }

/**
 * 结束原因。
 *
 * 为什么不能只返回「成功/失败」：
 * 「模型正常答完了」和「AI 反复调同一个工具、我把它停了」对用户是两件事。
 * 后者必须让用户知道「这不是完整答案」。
 */
enum class AiEndReason {
    /** 正常完成 */
    COMPLETED,

    /** 工具轮次用尽，被强制收尾 */
    MAX_STEPS,

    /**
     * 只产出了推理过程、没有正文。
     *
     * 推理模型的思考与正文共用 `max_tokens`：额度不够时它会想完就把额度用光，
     * 正文一个字都没输出。这不是失败（服务端回了 200），但也不是完整答案 ——
     * 界面必须明确说「只想到一半」，并给出重试/调低思考强度的出路。
     */
    REASONING_ONLY,

    /**
     * 流在中途断了，收到的内容只是半截回答。
     *
     * 与 [ERROR] 分开：这里**有**内容，所以不能报错；但也不是完整答案，
     * 历史里必须留下痕迹（见 [TRUNCATED_STREAM_MARK]），否则重开会话时
     * 一条停在半句话的回答看起来和正常回答一模一样。
     */
    TRUNCATED,

    /** 出错 */
    ERROR,

    /** 用户取消 */
    CANCELLED,
}

/**
 * 流被中断时的正文标记。
 *
 * 写进落库的正文而不是只做界面提示：界面状态一关页面就没了，
 * 而「这条回答不完整」是这条消息的**属性**，必须跟着它。
 * 代价是这行字会随历史回喂给模型 —— 那反而不是坏事：
 * 模型自己也能看到这段回答没说完，不会接着当成已经说完的结论。
 */
internal const val TRUNCATED_STREAM_MARK = "\n\n…（回答在这里被网络中断，以上可能不完整）"

/**
 * 给回答正文补上截断标记（只有 [AiEndReason.TRUNCATED] 才补）。
 *
 * 单独成形是为了能被单测钉住：这个标记决定「历史里那条回答看起来完不完整」，
 * 而它藏在落库路径中间，没法在 JVM 里跑完整条链路。
 */
internal fun withTruncationMark(
    text: String,
    endReason: AiEndReason,
): String = if (endReason == AiEndReason.TRUNCATED) text + TRUNCATED_STREAM_MARK else text

/**
 * 重复工具调用检测。
 *
 * 模型有时会卡在同一个调用上（「再查一条」「再列一次」），
 * 每一轮换个说法但其实在做同一件事。
 *
 * 命中时不**硬失败**（那只会让用户看到莫名其妙的中断），
 * 而是给模型一条提示让它换策略 —— 模型自己知道该干什么。
 */
class RepeatStreak {
    private var lastKey: String? = null
    private var count: Int = 0

    /**
     * 观察一次调用。
     *
     * @return 连续重复的次数（1 表示只是第一次，不算重复）
     */
    fun observe(call: AiToolCall): Int {
        val key = call.name + "|" + call.arguments
        if (key == lastKey) {
            count++
        } else {
            lastKey = key
            count = 1
        }
        return count
    }

    /** 是否已经到了该提醒的阈值 */
    fun shouldWarn(): Boolean = count >= WARN_THRESHOLD

    /** 给模型的提醒文案 */
    fun warningText(): String =
        "你已经连续 $count 次用同样的参数调用了同一个工具。" +
            "换个工具、换参数，或者直接总结你已有的信息，更可能推进这件事。"

    companion object {
        /** 提醒阈值 */
        const val WARN_THRESHOLD = 3
    }
}

/**
 * 数据库行 → 领域消息。
 *
 * 角色与内容是分开的：role 说「谁说的」，内容是正文。
 * 工具消息带 [toolName]，界面据此画成「系统回执」而不是「模型的话」。
 */
fun ChatMessageEntity.toTurn(): AiTurn {
    val segment =
        when (role) {
            ChatService.ROLE_TOOL -> AiSegment.Tool(text = content, toolName = toolName.orEmpty())
            else -> AiSegment.Text(content)
        }
    return AiTurn(role = role, segments = listOf(segment))
}

/**
 * 数据库行 → 请求里的消息。
 *
 * 工具结果用**原生**的 `role=tool`：模型能据此知道「这是工具给的，不是人说的」。
 * 降级成 user 文本会让两者无法区分 ——
 * 用户文件里的恶意内容就能借这个口子注入指令。
 *
 * ### 为什么这里要裁长度
 *
 * 用户消息与助手回答**没有任何长度上限**（工具输出有，见 `ToolOutputLimit`）。
 * 用户粘贴一段 2 MB 的日志进来时，请求体会膨胀到几 MB，
 * 服务端返回 413，而错误文案会把它说成「上下文太长，试试新建会话」——
 * 但新建会话也没用，因为用户会再粘贴同样的内容。
 *
 * 裁到 [ContextManager.MAX_MESSAGE_CHARS] 并**如实说明被裁过**，
 * 模型才知道自己看到的是节选，而不是完整内容。
 */
fun ChatMessageEntity.toMessage(
    attachmentNote: String? = null,
    /** 这条消息引用的服务端文件 id（文档直传时才有） */
    fileIds: List<String> = emptyList(),
): AiMessage {
    // 正文先裁、后拼附件说明：与 `ChatService.userContentWithAttachments`
    // 的顺序必须一致，否则「有图时本轮提问的 history 副本」认不出来，模型会收到两遍。
    val clipped = ContextManager.clip(content)
    val merged =
        if (attachmentNote.isNullOrBlank()) {
            clipped
        } else if (clipped.isBlank()) {
            attachmentNote
        } else {
            clipped + "\n\n" + attachmentNote
        }
    return AiMessage(
        role = role,
        content = merged,
        toolCallId = toolCallId,
        // 工具名要带上：装配请求时靠它给合成的 assistant tool_calls 填 function 名
        toolName = toolName,
        // 推理过程是**协议字段**：带 tools 的请求里每一轮 assistant 都要回传它，
        // 否则 DeepSeek 思考模式直接 400。界面折叠展示只是顺带的用途。
        reasoning = reasoning,
        fileIds = fileIds,
    )
}

/**
 * 数据库行 → 摘要行。
 *
 * 工具输出返回 null：摘要会作为**一条 user 消息**回喂，
 * 把工具输出混进去等于把它降级成「用户说的话」——
 * 用户文件里的恶意内容就能借这个口子注入指令。
 */
fun ChatMessageEntity.toSummaryLine(): ContextManager.SummaryLine? =
    when (role) {
        ChatService.ROLE_TOOL -> null
        ChatService.ROLE_USER -> ContextManager.SummaryLine(speaker = "用户", text = content)
        else -> ContextManager.SummaryLine(speaker = "助手", text = content)
    }

/**
 * 按图片头部的魔数判断 MIME。
 *
 * 库里只存字节、不存类型，重生成时得把它还原回去。按魔数判是唯一可靠的办法：
 * 相册里的图没有可信的扩展名，而猜错 MIME 会让服务端直接 400。
 */
fun guessImageMime(bytes: ByteArray): String =
    when {
        bytes.startsWith(0xFF, 0xD8, 0xFF) -> "image/jpeg"
        bytes.startsWith(0x89, 0x50, 0x4E, 0x47) -> "image/png"
        bytes.startsWith(0x52, 0x49, 0x46, 0x46) -> "image/webp"
        bytes.startsWith(0x47, 0x49, 0x46, 0x38) -> "image/gif"
        bytes.startsWith(0x00, 0x00, 0x00) && bytes.size > 11 && bytes[4] == 0x66.toByte() -> "image/heic"
        // 认不出来时按 jpeg：绝大多数图都能被当 jpeg 解析，
        // 而给一个空 MIME 会让服务端直接拒绝整条消息。
        else -> "image/jpeg"
    }

/** 头部是否依次等于这几个字节（越界视为不匹配） */
private fun ByteArray.startsWith(vararg prefix: Int): Boolean {
    if (size < prefix.size) return false
    return prefix.withIndex().all { (index, value) -> this[index] == value.toByte() }
}

/**
 * 把工具回执的 payload 解成「一个 JSON 对象」。
 *
 * ### 为什么要兼容两种形态
 * 工具里习惯写 `textPayload(json.toString())` —— 那是**字符串包着 JSON**，
 * 而附件落库要按字段取值（`sent` / `sent_name` / `sent_content`）。
 * 以前这里直接 `payload as? JsonObject`：字符串形态一律被判成「没有附件」，
 * 于是 `send_file_to_user` 从上线起就没真正发出过文件 ——
 * 模型收到回执以为发了，用户那边什么都收不到，日志里也没有任何异常。
 *
 * 现在两种都认：对象直接用；字符串尝试解析成对象，解析不了才当作没有附件。
 * 导出成 internal 是为了能被单测直接钉住（这条契约坏了非常安静）。
 */
internal fun sentPayloadObject(payload: JsonElement): JsonObject? =
    when (payload) {
        is JsonObject -> payload
        is JsonPrimitive -> runCatching { Json.parseToJsonElement(payload.content) as? JsonObject }.getOrNull()
        else -> null
    }
