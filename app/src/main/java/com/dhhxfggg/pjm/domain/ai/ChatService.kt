package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticRetrieval
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.gate.PolicyGate
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import com.dhhxfggg.pjm.domain.ai.search.SearchAccessResolver
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import com.dhhxfggg.pjm.domain.ai.tool.isSessionGrantable
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 *
 * 裁决由 [PolicyGate] 做（确定性本地规则，不依赖模型判断）；
 * 执行只走已注册的工具。
 * 对话历史只有一个所有者：历史一律从数据库读，不另存内存副本；工具结果也落库。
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
        private val contextBudgetStore: ChatContextBudgetStore,
    ) {
        /**
         * 一次待批准的请求。
         *
         * @property id 请求标识（用于应答时对上号）
         * @property toolName 工具名（界面显示用）
         * @property description 给用户看的一句话：这个操作要做什么（可延迟本地化）
         * @property impact 说明可不可逆（可延迟本地化）
         */
        data class ApprovalRequest(
            val id: String,
            val toolName: String,
            val description: UiText,
            val impact: UiText,
            /**
             * 这一轮属于哪个会话。
             *
             * 「本次会话内不再询问」的授权**只在这个会话里生效**：没有它时
             * [sessionGrants] 只能全局记账，用户在 A 会话点的「本次允许」
             * 会让 B 会话的同类操作也静默执行 —— 授权边界比文案承诺的宽。
             */
            val sessionId: String,
            /**
             * 这张卡上的「本会话内不再询问」是否可用。
             *
             * 只读与联网检索可用；写入/设置/下载/删除/系统操作不可用 ——
             * 它们永远逐次确认（见 [AiActionClass.isSessionGrantable]）。
             */
            val canRemember: Boolean,
            /** 授权表键：只读正文按具体文件分开，其余按工具名 */
            val grantKey: String,
            /**
             * 工具自己声明的要点（见 [com.dhhxfggg.pjm.domain.ai.tool.AiTool.approvalHighlights]）。
             * 参数摘要回答「这次带什么参数」，要点回答「这次要授予什么」——
             * 安装插件时后者才是用户真正在批准的东西。空列表表示没有额外要点。
             * 条目是 [UiText]：插件名/主机等外部数据原样保留，宿主标签按当前语言取资源。
             */
            val highlights: List<UiText> = emptyList(),
        )

        /** 当前待批请求（审批生命周期在 [ChatApprovalCoordinator]） */
        val pendingApproval: StateFlow<ApprovalRequest?> get() = approvals.pendingApproval

        /** 用户对当前待批请求做出决定；会话不一致时忽略 */
        fun respondToApproval(
            approved: Boolean,
            rememberForSession: Boolean = false,
            sessionId: String? = null,
        ) {
            approvals.respond(approved, rememberForSession, sessionId)
        }

        /** 各会话内已授权的工具名；按会话分键，记账与清理都收在 [SessionGrants] */
        private val sessionGrants = SessionGrants()

        /**
         * 跨轮的外发片段。单轮列表不够：模型可以在上一问读文件、这一问搜索。
         * 生命周期跟会话走，删会话/清历史时同步清理。
         */
        private val outboundGuard = SessionOutboundGuard()

        private val attachmentPreparer =
            ChatAttachmentPreparer(
                chatDao = chatDao,
                providerStore = providerStore,
                fileUploader = fileUploader,
                attachmentStore = attachmentStore,
                imageStore = imageStore,
                cabinetFiles = cabinetFiles,
            )

        private val approvals = ChatApprovalCoordinator(sessionGrants)

        private val answerStore =
            ChatAnswerStore(
                chatDao = chatDao,
                attachmentStore = attachmentStore,
                imageStore = imageStore,
            )

        private val toolRunner =
            ChatToolRunner(
                toolRegistry = toolRegistry,
                sessionGrants = sessionGrants,
                approvals = approvals,
                outboundGuard = outboundGuard,
            )

        private val contextProvider = ChatContextProvider(memoryStore, knowledgeStore, semanticRetrieval)
        private val requestAssembler =
            ChatRequestAssembler(
                chatDao = chatDao,
                digestStore = digestStore,
                personaStore = personaStore,
                contextProvider = contextProvider,
                attachmentNotes = { rows -> attachmentPreparer.attachmentNotes(rows) },
                pluginHints = ::pluginHintBlocks,
            )

        private fun pluginHintBlocks(cue: String?): List<String> = listOfNotNull(PluginMatchHint.render(PluginMatchHint.match(PluginHintRegistry.current(), cue)))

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
            outboundGuard.forget(sessionId)
            approvals.cancelPending(sessionId)
        }

        /** 清空全部聊天记录 */
        suspend fun clearAll() {
            // 先删文件再删行：反过来的话行没了、文件名查不出，图片会永远留在目录里。
            imageStore.clearAll()
            attachmentStore.clearAll()
            chatDao.clearAllChat()
            digestStore.clearAll()
            sessionGrants.clear()
            outboundGuard.clear()
            approvals.cancelPending(null)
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
            val doomedIds = doomed.map { it.id }.toHashSet() // 一次 join 取全会话附件，避免逐条查 N+1
            chatDao.attachmentsOfSession(sessionId).filter { it.messageId in doomedIds }.mapNotNull { it.localName }.forEach { name ->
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
                    ?: return ChatResult.Failed(AiFailureMessages.str(R.string.ai_err_regen_not_found))
            // ### 只能重新生成**最后一条**回答
            // [replaceFrom] = target.id 会删掉 target 及其之后的**全部**消息
            // （`ChatDao.deleteMessagesFrom` 的条件是 `id >= :fromId`）。
            // 对历史中间某条重新生成，等于静默删掉它之后的整段对话 ——
            // 用户点的是「重答这一条」，丢的是后面十几轮。
            //
            // 界面上只对最后一条渲染按钮，但那只是第一道栅栏；真正拦住调用方的是这里。
            val tail = messages.count { it.id > target.id }
            if (tail > 0) {
                return ChatResult.Failed(AiFailureMessages.template(R.string.ai_err_regen_not_last, AiFailureMessages.num(tail)))
            }
            // 往上找最近的一条用户消息：那就是这次的输入
            val userMessage =
                messages
                    .filter { it.id < target.id && it.role == ROLE_USER }
                    .lastOrNull() ?: return ChatResult.Failed(AiFailureMessages.str(R.string.ai_err_regen_question_not_found))
            // 用户消息还在库里（我们没删它），所以直接问，不再插一条。
            // 文本与图片都要显式带上：那条用户消息在库里记着自己的附件，
            // 重生成要发的是**同一张**，而不是重新挑一张。
            val userAttachments = chatDao.attachmentsOfMessage(userMessage.id)
            val imageInputs = attachmentPreparer.visionInputsOf(userAttachments)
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
                currentText = attachmentPreparer.userContentWithAttachments(userMessage.content, userAttachments),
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
            /** 思考过程增量回调，供界面实时展示 */
            onReasoningDelta: (String) -> Unit = {},
            /** 工具开始/完成事件，供界面逐条实时展示（不等整轮结束） */
            onToolEvent: (ToolStreamEvent) -> Unit = {},
        ): ChatResult {
            if (providerRegistry.providers().isEmpty()) AiStartupGate.awaitReady()
            val now = System.currentTimeMillis()
            // 本地附件先落盘再写行：先写行后落盘的话，落盘失败会留下一条指向不存在文件的记录，
            // 界面每次渲染都要处理一次「读不出来」。
            //
            // 落盘失败不阻断发送：那一行照样建，`localName` 留空，
            // 气泡上显示成「文件已失效」。把整条消息拒掉更糟 ——
            // 用户看到的是「点了发送什么都没发生」，而文字其实是可以发出去的。
            // 落盘与正文解码都是同步 IO/CPU：点发送后直接跑在 viewModelScope(Main) 上，
            // 多张大图写盘会掉帧。整段下移到 IO，仅 UI 回调用留在调用方。
            val prepared =
                withContext(Dispatchers.IO) {
                    attachments.map { out ->
                        val localName = (out as? OutgoingAttachment.Bytes)?.let { attachmentPreparer.persistBytes(it) }
                        val row = attachmentPreparer.run { out.toRow(localName = localName, createdAt = now) }
                        // 文本类附件在**落库那一刻**把正文取下来存进行里：
                        // 之后每轮装配请求都直接用，不再读盘、不再猜编码。
                        row.copy(text = attachmentPreparer.extractText(row, out))
                    }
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
                runCatching { attachmentPreparer.uploadDocuments(storedId) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        PjmLogger.w(TAG, "文档上传失败，退回渲染成图片", e)
                    }
                // 图片读取 + PDF 渲染可能几百毫秒（多张 MB 级图 / 最多 5 页 1600px），
                // 不能留在主线程；visionInputsOf 内部已整体切到 IO。
                val visionInputs = attachmentPreparer.visionInputsOf(prepared)
                return ask(
                    sessionId = sessionId,
                    inputImages = visionInputs,
                    // 文本交给 ask：有图时它要与图合并，无图时它已在 history 里。
                    // 这里带上附件说明，是为了让「有图 + 有附件」那条去重分支认得出
                    // history 里同一句话（见 RemoteAiProvider 的 currentTurnDedupIndex）。
                    currentText = attachmentPreparer.userContentWithAttachments(text, prepared),
                    contextWindow = contextWindow,
                    mood = effectiveMood,
                    onDelta = onDelta,
                    onReset = onReset,
                    onReasoningDelta = onReasoningDelta,
                    onToolEvent = onToolEvent,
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
            onReasoningDelta: (String) -> Unit = {},
            onToolEvent: (ToolStreamEvent) -> Unit = {},
        ): ChatResult {
            // 闸门读两样东西：动作类别的三档，以及逐个能力的停用名单。
            // 名单在**这一轮开始时**读一次并整轮沿用 —— 与策略快照同一个口径：
            // 同一轮里前后两次裁决必须一致，否则模型会看到「刚才还能用，现在不能」。
            val disabled = toolPreferences.loadDisabled()
            sessionGrants.syncPolicyEpoch(toolPreferences.loadPolicyEpoch())
            // 被停用的能力，既有授权一并撤销。
            //
            // 否则「停用 → 重新启用」会变成一次**隐形的放行恢复**：
            // 用户以为重新启用等于回到默认（会问），实际恢复了上次点的「本会话不再询问」，
            // 重新启用的第一次执行直接静默跑掉。
            // 放在这里而不是设置页：任何停用路径都要生效，不依赖调用方记得调。
            disabled.forEach { sessionGrants.revokeTool(it) }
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
                    ?: return ChatResult.Unavailable(selection.capabilities.reason ?: AiFailureMessages.str(R.string.ai_err_ai_unavailable))
            val reasoningSink = ReasoningSink(onReasoningDelta).attach(provider)
            try {
                var round = 0
                // 重复调用检测：模型卡在同一个调用上时，给它一次提示换策略，
                // 而不是让它撞墙（撞墙的表现是「突然停了」，用户看不懂）。
                val streak = RepeatStreak()
                // 硬约束：同一个调用本轮只真正执行一次（[RepeatStreak] 只是建议，模型仍可能重复提案）
                val executed = mutableSetOf<String>()
                // 工具本轮取回、还没回喂给模型的图片。
                // 每次请求带上后即清空 —— 图片很贵，只在取回后的那一轮发一次。
                val pendingToolImages = mutableListOf<ToolImage>()
                // AI 本轮要发给用户的文件（`send_file_to_user`）：挂到最终回答下面。
                // 放在这一层而不是工具里：工具不碰聊天记录，写入只由 finish 做。
                val sentFiles = mutableListOf<ChatAttachmentEntity>()
                // 整轮合计 token（多步工具轮会重发历史，只看最后一轮会低估）
                var usageTotal = AiTokenUsage.NONE
                // 最后一次请求用量：只由它决定「上下文占了多少」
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
                                return answerStore.finish(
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
                                return answerStore.finish(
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
                                PjmLogger.i(TAG, "工具提议全部重复，提前收尾：session=$sessionId round=$round")
                                break
                            }
                            for (call in fresh) {
                                onToolEvent(ToolStreamEvent.Started(call.name))
                                val envelope = toolRunner.runTool(sessionId, call, gate)
                                onToolEvent(ToolStreamEvent.Finished(call.name, envelope.kind))
                                // 看图工具会带回图片字节：暂存起来，下一轮请求随工具结果一起回喂。
                                // 图片字节不落库（本轮有效），只有文本回执照常写进历史。
                                pendingToolImages.addAll(envelope.images)
                                attachmentPreparer.collectSentFiles(envelope, sentFiles)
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
                        answerStore.finish(
                            sessionId = sessionId,
                            // 模型连续调完工具后最后一轮没给文字总结时，不能整轮判失败：
                            // 工具回执本身就是这一轮的真实成果，把它作为回答兜底展示。
                            raw = final.text.ifBlank { answerStore.toolFallbackText(sessionId, beforeId) },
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
            } finally {
                reasoningSink.clear()
            }
        }

        /** 请求装配委托给 [ChatRequestAssembler]；历史/预算/摘要/记忆注入的细节见该类。 */
        private suspend fun buildRequest(
            sessionId: String,
            streak: RepeatStreak? = null,
            inputImages: List<ToolImage> = emptyList(),
            currentText: String? = null,
            beforeId: Long = 0L,
            excludeIds: Set<Long> = emptySet(),
            toolImages: List<ToolImage> = emptyList(),
            contextWindow: Int? = null,
            mood: MoodState? = null,
        ): AiRequest =
            requestAssembler.build(
                sessionId = sessionId,
                streak = streak,
                inputImages = inputImages,
                currentText = currentText,
                beforeId = beforeId,
                excludeIds = excludeIds,
                toolImages = toolImages,
                contextWindow = contextWindow,
                contextBudget = contextBudgetStore.loadMode(),
                mood = mood,
            )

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
                val reason: UiText,
            ) : ChatResult()

            data class Failed(
                val message: UiText,
            ) : ChatResult()
        }

        companion object {
            const val ROLE_USER = "user"
            const val ROLE_ASSISTANT = "assistant"
            const val ROLE_TOOL = "tool"

            /** 工具调用轮次上限 */
            const val MAX_TOOL_ROUNDS = 4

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

            private const val TITLE_MAX = 20

            /**
             * 基础 system prompt（身份与任务）。
             *
             * 安全约束**不在这里**——由 [ToolEnvelope.instruction] 追加在后面，
             * 而且必须带真实的随机结束标记。它是「安全约束」，要放在最后
             * （提示词里越靠后越被遵守）。身份、任务、安全边界各司其职，不揉成一段话。
             */
            internal val SYSTEM_PROMPT =
                "你是 PJM 资源柜的助手。资源柜是用户的本地文件库。\n" +
                    "你可以用工具查看资源柜里的文件、读应用诊断日志来排查问题。\n" +
                    "回答用中文，简洁直接；不要编造你没有从工具里看到的信息。"
        }
    }
