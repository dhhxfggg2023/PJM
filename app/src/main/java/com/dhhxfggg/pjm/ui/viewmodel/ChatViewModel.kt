package com.dhhxfggg.pjm.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.AiEndReason
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.ChatService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 聊天页的状态层。
 *
 * 界面只认这里的 [UiState]，不直接碰 [ChatService] ——
 * 状态组合多（未配置 / 空 / 生成中 / 不可用 / 失败 / 有内容），
 * 散在界面里判断会很快变成一堆 if。
 *
 * ### 会话列表挂在 VM 上而不是界面上
 * 会话列表要跨页面保留（切到设置页再回来还在），挂在界面上的 remember 会丢。
 *
 * ### 流式文本**单独**一个流
 * 流式正文在 [streaming] 里，**不在** [UiState.messages] 里。
 * 混在一起会有个具体的坏处：每来一个 token 都要复制整份消息列表，
 * 列表里的每条消息都要重新算一次 equals —— 白白浪费。
 * 单独一个流之后，token 到达只重组「正在生成的那一条」。
 */
@HiltViewModel
class ChatViewModel
    @Inject
    constructor(
        private val chatService: ChatService,
        private val providerStore: AiProviderStore,
        private val personaStore: AiPersonaStore,
    ) : ViewModel() {
        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()

        private val _sessions = MutableStateFlow<List<ChatSessionEntity>>(emptyList())
        val sessions: StateFlow<List<ChatSessionEntity>> = _sessions.asStateFlow()

        /**
         * 正在流式输出的正文。
         *
         * 单独一个流的原因见类注释。
         */
        private val _streaming = MutableStateFlow("")
        val streaming: StateFlow<String> = _streaming.asStateFlow()

        /**
         * 正在等待用户批准的请求；null = 没有。
         *
         * 闸门裁决成「要问一次」时，工具执行会**挂起**在这里，
         * 等用户在提议卡上点「允许 / 拒绝」。
         */
        val pendingApproval: StateFlow<ChatService.ApprovalRequest?> = chatService.pendingApproval

        /**
         * 用户对当前待批准的请求做出决定。
         *
         * @param rememberForSession true = 本会话内同类操作不再询问
         *   （删除类除外 —— 不可逆的操作永远逐次确认）
         */
        fun respondToApproval(
            approved: Boolean,
            rememberForSession: Boolean = false,
        ) {
            chatService.respondToApproval(approved, rememberForSession)
        }

        /** 流式缓冲：攒够了再发布 */
        private val buffer = StreamingBuffer()

        /** 当前这次请求的协程，取消生成靠它 */
        private var sendJob: Job? = null

        /**
         * 插话：生成中用户又发的一条。只保留最新一条 —— 后来的插话覆盖前面的，
         * 避免堆一队列让用户在取消后连吃好几个旧问题。
         */
        private data class PendingSend(
            val text: String,
            val imageBytes: ByteArray?,
            val imageMimeType: String?,
        )

        private var pendingSend: PendingSend? = null

        /**
         * 当前轮次的回滚锚点：用户消息落库后由 [onUserMessageStored] 记下它的 id。
         * 取消/插话时用它把这一轮的提问与工具回执整段删掉。
         */
        private var currentRoundUserId: Long? = null
        private var currentRoundSessionId: String? = null

        init {
            refresh()
        }

        /** 重新读会话列表与配置状态 */
        fun refresh() {
            viewModelScope.launch {
                _sessions.value = chatService.sessions()
                // 「配没配好」与「用哪个模型」都只能问 store ——
                // 聊天页顶栏要显示当前模型，用户得知道是谁在回答。
                // 两件事同一次读，避免出现「配置了但模型名为空」的中间态。
                val active = providerStore.loadActive()
                // 人格同理：会话可能指定了自己的人格，也可能跟随全局默认。
                val book = personaStore.load()
                val sessionId = _state.value.sessionId
                val overrideId = sessionId?.let { chatService.sessionPersonaId(it) }
                _state.update {
                    it.copy(
                        configured = active != null,
                        modelLabel = active?.currentModel?.label ?: active?.currentModelName.orEmpty(),
                        providerLabel = active?.displayName.orEmpty(),
                        // 上下文窗口随模型走：换模型后占用率的分母要跟着换。
                        contextWindow = active?.currentModel?.contextWindow,
                        // 「这模型能不能看图」也是逐模型的：换了纯文本模型，
                        // 发图入口要跟着消失，而不是让用户点了才收到 400。
                        supportsVision = active?.currentModel?.supportsVision,
                        personaBook = book,
                        sessionPersonaId = overrideId,
                        personaLabel = personaLabelOf(book, overrideId),
                    )
                }
            }
        }

        /**
         * 改这个对话用的人格。
         *
         * @param personaId null = 跟随全局默认。
         *
         * ### 为什么要写进会话而不是只改内存
         * 用户在一个对话里切换到「简洁助手」，下次进来应该还是它 ——
         * 只改内存的话，切一次 Tab 回来就变回默认，用户会以为切换没生效。
         */
        fun setSessionPersona(personaId: String?) {
            viewModelScope.launch {
                // 还没有会话时先记在状态里，等第一条消息建会话后再落库
                // （见 send 里的 sessionPersonaId 补写）。
                val sessionId = _state.value.sessionId
                if (sessionId != null) {
                    chatService.setSessionPersona(sessionId, personaId)
                }
                val book = _state.value.personaBook
                _state.update {
                    it.copy(
                        sessionPersonaId = personaId,
                        personaLabel = personaLabelOf(book, personaId),
                    )
                }
            }
        }

        /**
         * 人格在顶栏/弹窗里显示的名字。
         *
         * 没起名时退回人格正文的前几个字 —— 显示「未命名」会让用户
         * 在好几份没起名的人格之间完全无法区分。
         */
        private fun personaLabelOf(
            book: AiPersonaBook,
            personaId: String?,
        ): String {
            val persona = book.resolve(personaId)
            return persona.name.ifBlank { persona.prompt.trim().take(12) }
        }

        /** 打开一个已有会话 */
        fun openSession(sessionId: String) {
            viewModelScope.launch {
                val messages = chatService.messages(sessionId)
                // 会话自己的人格要一起读出来：顶栏与切换弹窗都靠它。
                val overrideId = chatService.sessionPersonaId(sessionId)
                val book = personaStore.load()
                // 「上一次用量」要从历史里恢复，不能只留在内存里。
                //
                // 它驱动输入框下方那行的「上下文占用」——只靠 send 之后的实时值的话，
                // 用户切走再切回来（或重启应用）这一项就凭空消失，
                // 而那恰恰是他最想确认「还能聊多久」的时刻。
                // 取最后一条**带用量**的助手消息：工具回执、用户消息都不带 token。
                val lastUsageMsg =
                    messages.lastOrNull {
                        it.role == ROLE_ASSISTANT && (it.promptTokens > 0 || it.completionTokens > 0)
                    }
                _state.update {
                    it.copy(
                        sessionId = sessionId,
                        messages = messages,
                        error = null,
                        unavailable = null,
                        personaBook = book,
                        sessionPersonaId = overrideId,
                        personaLabel = personaLabelOf(book, overrideId),
                        lastUsage =
                            lastUsageMsg?.let { m ->
                                AiTokenUsage(
                                    // 占用量优先取单独那一列；早于这一列存在的旧消息
                                    // 只能退回合计值 —— 那会偏大，但比显示 0 诚实。
                                    promptTokens = m.contextTokens.takeIf { it > 0 } ?: m.promptTokens,
                                    completionTokens = m.completionTokens,
                                    reasoningTokens = m.reasoningTokens,
                                    cachedTokens = m.cachedTokens,
                                )
                            },
                        lastRounds = lastUsageMsg?.requestRounds?.takeIf { r -> r > 0 } ?: 1,
                    )
                }
                clearStreaming()
            }
        }

        /** 新建会话并进入 */
        fun newSession() {
            _state.update {
                it.copy(
                    sessionId = null,
                    messages = emptyList(),
                    error = null,
                    unavailable = null,
                    // 新会话没有任何历史 → 用量与轮数必须一起归零。
                    // 留着上一个会话的数字会让「上下文占用」继续显示旧值，
                    // 而那正好是判断「要不要开新会话」的依据 —— 它必须是新的。
                    lastUsage = null,
                    lastRounds = 1,
                    // 新会话继承「跟随默认」：人格是有上下文的，
                    // 上一个对话选的临时人格不该自动带到下一个话题里。
                    sessionPersonaId = null,
                    personaLabel = personaLabelOf(it.personaBook, null),
                )
            }
            clearStreaming()
        }

        /**
         * 发送一条消息。
         *
         * ### 为什么流式正文**不**进 [UiState]
         * 见类注释。消息列表与流式正文是两个独立的数据源，
         * 界面各订阅各的。
         *
         * ### 忙判断必须在协程外同步完成
         * 只靠协程里那条 `isBusy = true` 挡不住连点：两次点击都在协程真正开始前
         * 通过了检查。所以这里先用 [sendJob] 做一次同步占位，协程里只负责收尾。
         */
        fun send(
            text: String,
            imageBytes: ByteArray? = null,
            imageMimeType: String? = null,
        ) {
            val trimmed = text.trim()
            // 只有图没有字也是合法请求，所以判定条件是「有字或有图」。
            // 但两者都空时直接返回 —— 那是误触。
            if (trimmed.isEmpty() && imageBytes == null) return

            // 插话：生成中又发了一条 —— 记住最新这条，取消当前这轮，
            // 等它真正退出后由收尾逻辑消费这条插话。
            if (sendJob?.isActive == true || _state.value.isBusy) {
                pendingSend = PendingSend(trimmed, imageBytes, imageMimeType)
                sendJob?.cancel()
                return
            }
            launchRound(trimmed, imageBytes, imageMimeType)
        }

        /**
         * 真正启动一轮发送。
         *
         * 取消与正常结束的收尾都在这里统一处理：
         * - 正常完成：applyResult 落状态、显示回答；
         * - 被取消：回滚这一轮已落库的提问与工具回执（像没发生过），不显示错误；
         * - 收尾后若 [pendingSend] 有插话，消费它启动下一轮。
         */
        private fun launchRound(
            trimmed: String,
            imageBytes: ByteArray?,
            imageMimeType: String?,
        ) {
            _state.update { it.copy(isBusy = true, error = null, unavailable = null, endNote = null) }
            buffer.reset()
            _streaming.value = ""
            currentRoundUserId = null
            currentRoundSessionId = null

            val job =
                viewModelScope.launch {
                    // 先把用户消息显示出来：会话 id 可能还没有
                    var sessionId = _state.value.sessionId
                    if (sessionId == null) {
                        // 纯图片消息没有文字，标题得给个说法 —— 否则会话列表里
                        // 会出现一堆空白标题，用户完全分不清哪个是哪个。
                        val created = chatService.createSession(trimmed.ifBlank { IMAGE_ONLY_LABEL })
                        sessionId = created.id
                        _state.update { it.copy(sessionId = created.id) }
                        // 新会话：把「发送前选好的人格」补写进去。
                        // 用户在还没开始对话时就能切人格，那时没有会话可写。
                        val pendingPersona = _state.value.sessionPersonaId
                        if (pendingPersona != null) {
                            chatService.setSessionPersona(created.id, pendingPersona)
                        }
                    }
                    currentRoundSessionId = sessionId
                    val result =
                        chatService.send(
                            sessionId = sessionId,
                            text = trimmed,
                            imageBytes = imageBytes,
                            imageMimeType = imageMimeType,
                            onDelta = { delta ->
                                buffer.append(delta)
                                publishIfDue()
                            },
                            // 模型要先调工具再回答时，撤掉上一段正文重来
                            onReset = {
                                buffer.reset()
                                _streaming.value = ""
                            },
                            // 提问一旦落库就通知界面回读，并记下回滚锚点。
                            onUserMessageStored = { storedSessionId ->
                                currentRoundUserId =
                                    chatService.messages(storedSessionId).lastOrNull { it.role == ChatService.ROLE_USER }?.id
                                refreshMessages(storedSessionId)
                            },
                        )
                    // 走到这里说明请求正常完成（没被取消）：落结果。
                    flushStreaming()
                    applyResult(result, sessionId)
                    _sessions.value = chatService.sessions()
                }
            sendJob = job
            job.invokeOnCompletion { cause ->
                // 收尾与消费插话在同一个协程里串行，保证「先回滚完再发下一条」。
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    // 只有「被取消」才回滚：正常完成（cause == null）不动历史。
                    if (cause is CancellationException) {
                        rollbackCurrentRoundSync()
                    }
                    // 收尾必须**无条件**回到空闲态：正常完成也要清。
                    // 这里而不是 applyResult 里清的原因见 [finishRoundSync]。
                    finishRoundSync()
                    drainPendingSync()
                }
            }
        }

        /**
         * 一轮结束：把界面从「生成中」拉回空闲。
         *
         * 放在收尾协程里做、且不看结局，是因为「这一轮结束了」这件事
         * 只有 `invokeOnCompletion` 说得准。写在成功分支里会漏掉两条路：
         * - [applyResult] 在会话已切走时提前 return（结果属于别的会话）；
         * - 被取消时 [rollbackCurrentRoundSync] 的锚点为空会提前 return。
         * 漏掉的后果不是少个转圈：`isBusy` 卡在 true 会让输入栏一直显示停止键，
         * 用户按「发送」走的是插话分支 —— 把消息塞进待发队列、取消一个已经结束的 job，
         * 表现为「发出去的消息永远没有回答」。
         */
        private fun finishRoundSync() {
            _state.update { it.copy(isBusy = false) }
        }

        /**
         * 重新读一次会话里的消息。
         *
         * 单独抽出来是因为有两个地方需要它：提问落库后的回读（让它马上出现），
         * 以及请求结束后的回读（让回答入库后出现）。
         */
        private suspend fun refreshMessages(sessionId: String) {
            _state.update { it.copy(messages = chatService.messages(sessionId)) }
        }

        /**
         * 读一张聊天附图。
         *
         * 界面拿到的是文件名，字节要在这里按需读 —— 见 `ChatImageStore` 的说明。
         * 放到 IO 线程：列表随手一滚会同时要好几张，同步读会卡住主线程。
         */
        suspend fun imageOf(name: String): ByteArray? = withContext(Dispatchers.IO) { chatService.loadImage(name) }

        /** 处理一次请求的结果：成功重载消息，失败/不可用分别落到对应状态 */
        private suspend fun applyResult(
            result: ChatService.ChatResult,
            sessionId: String,
        ) {
            // 会话已经切走或删掉了：这段结果属于另一个会话，落到当前界面上会串台。
            // 典型场景是「生成到一半删掉这个会话」—— 结果晚到一步，
            // 会把一段回答或一条错误塞进刚新建的空会话里。
            if (_state.value.sessionId != sessionId) return
            when (result) {
                is ChatService.ChatResult.Success -> {
                    // 回答已经落库，所以**清掉流式气泡** ——
                    // 不清的话界面上会同时出现「流式的那一条」和「落库的那一条」，
                    // 同一段回答显示两遍。
                    clearStreaming()
                    refreshMessages(sessionId)
                    _state.update {
                        it.copy(
                            error = null,
                            // 最近一轮的用量：顶栏/尾行显示「这一问花了多少」。
                            // 不累积到会话级 —— 用户问的是「这一问」，
                            // 而历史累计值没法归因到某条回答。
                            //
                            // 上下文占用取**最后一次请求**的输入量，不是整轮合计：
                            // 多步工具调用会把历史重发多遍，合计值远大于真实占用。
                            lastUsage = result.contextUsage.takeIf { u -> u.hasData } ?: result.usage.takeIf { u -> u.hasData },
                            lastRounds = result.rounds,
                            // 推理模型把额度全花在思考上、正文为空时，
                            // 必须明确告诉用户「这不是完整答案」，而不是让他对着
                            // 一段思考草稿猜「回答呢？」。
                            endNote =
                                when (result.endReason) {
                                    AiEndReason.REASONING_ONLY -> END_NOTE_REASONING_ONLY
                                    AiEndReason.MAX_STEPS -> END_NOTE_MAX_STEPS
                                    else -> null
                                },
                        )
                    }
                }

                is ChatService.ChatResult.Unavailable -> {
                    // 「不可用」与「失败」要分开：前者是「没配 AI 服务」，
                    // 界面应引导去设置；后者是「这次没成」，界面应提示重试。
                    clearStreaming()
                    _state.update { it.copy(unavailable = result.reason, error = null, endNote = null) }
                }

                is ChatService.ChatResult.Failed -> {
                    // 失败时**保留**流式气泡：那是模型已经吐出来的半截内容，
                    // 抹掉等于把用户已经看到的东西也抹了。
                    _state.update { it.copy(error = result.message, unavailable = null, endNote = null) }
                }
            }
        }

        /**
         * 重新生成某条助手消息的回答。
         *
         * 忙判断与 [send] 同理，必须在协程外同步做掉。
         */
        fun regenerate(messageId: Long) {
            val sessionId = _state.value.sessionId ?: return
            if (sendJob?.isActive == true || _state.value.isBusy) return
            currentRoundUserId = null
            currentRoundSessionId = null
            val job =
                viewModelScope.launch {
                    _state.update { it.copy(isBusy = true, error = null, unavailable = null) }
                    buffer.reset()
                    _streaming.value = ""
                    val result =
                        chatService.regenerate(
                            sessionId = sessionId,
                            messageId = messageId,
                            onDelta = { delta ->
                                buffer.append(delta)
                                publishIfDue()
                            },
                            onReset = {
                                buffer.reset()
                                _streaming.value = ""
                            },
                        )
                    flushStreaming()
                    applyResult(result, sessionId)
                    _sessions.value = chatService.sessions()
                }
            sendJob = job
            job.invokeOnCompletion { cause ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    // 重新生成被取消：旧回答还在，不回滚，只清掉半截流式正文。
                    // 恢复空闲态两种结局都要做，交给 [finishRoundSync]。
                    if (cause is CancellationException) {
                        clearStreaming()
                    }
                    finishRoundSync()
                    drainPendingSync()
                }
            }
        }

        /**
         * 停止生成：取消协程，并把这一轮已落库的提问与工具回执回滚掉。
         *
         * 取消会一路传到 provider 的 `continuation.invokeOnCancellation`，
         * 那里会 `eventSource.cancel()` 断掉 SSE 连接 —— 所以是真停，不是假装停。
         * 回滚在 job 的 invokeOnCompletion 里做，确保协程确实退出后才删库。
         */
        fun stop() {
            // 用户主动停止。排着的插话**不丢** —— 还原回输入框。
            //
            // 插话时输入框已经清空了（内容进了 pendingSend）。
            // 直接丢掉的话，用户会看到「输入了、点了发送、什么都没发生、内容没了」，
            // 而他完全不知道该做什么。还原回输入框至少内容还在，由他决定要不要再发。
            val pending = pendingSend
            pendingSend = null
            if (pending != null) {
                _state.update { it.copy(restoredDraft = pending.text) }
            }
            sendJob?.cancel()
        }

        /**
         * 界面取走还原回来的草稿。
         *
         * 取走即清空：否则重组一次就会把同一段草稿塞回去两次。
         */
        fun consumeRestoredDraft(): String? {
            val draft = _state.value.restoredDraft ?: return null
            _state.update { it.copy(restoredDraft = null) }
            return draft
        }

        /**
         * 回滚被取消的那一轮：删掉提问与之后的工具回执，像没发生过。
         *
         * 必须在 job 真正结束后调用（invokeOnCompletion），否则可能删到一半又写进来。
         * 是 suspend：由收尾协程串行调用，回滚完成才轮到消费插话。
         */
        private suspend fun rollbackCurrentRoundSync() {
            val sessionId = currentRoundSessionId
            val userId = currentRoundUserId
            currentRoundSessionId = null
            currentRoundUserId = null
            if (sessionId == null || userId == null) return
            runCatching { chatService.discardFrom(sessionId, userId) }
            clearStreaming()
            refreshMessages(sessionId)
            // 不在这里清 isBusy：恢复空闲态只有 [finishRoundSync] 一个出口，
            // 否则「锚点为空提前 return」那条路又会被漏掉。
        }

        /** 当前一轮收尾后，串行消费排着的插话（回滚已完成） */
        private fun drainPendingSync() {
            val next = pendingSend ?: return
            pendingSend = null
            launchRound(next.text, next.imageBytes, next.imageMimeType)
        }

        /** 到了发布间隔就发布一次 */
        private fun publishIfDue() {
            if (buffer.shouldPublish(System.currentTimeMillis())) {
                _streaming.value = buffer.publish()
            }
        }

        /** 把缓冲里剩下的全部发布出去 */
        private fun flushStreaming() {
            if (buffer.hasPending) {
                _streaming.value = buffer.publish()
            }
        }

        /** 清空流式正文 */
        private fun clearStreaming() {
            buffer.reset()
            _streaming.value = ""
        }

        /** 删除会话 */
        fun deleteSession(sessionId: String) {
            viewModelScope.launch {
                // 删的正是正在生成的那个会话：先停掉再删。
                //
                // 不停的话，请求结束时那条回答的插入会撞上已经被删掉的外键，
                // 在协程里抛 `SQLiteConstraintException` —— 崩溃点离「点删除」
                // 隔了几十秒，日志里完全看不出关联。
                if (_state.value.sessionId == sessionId) stop()
                chatService.deleteSession(sessionId)
                if (_state.value.sessionId == sessionId) newSession()
                _sessions.value = chatService.sessions()
            }
        }

        /** 清空全部聊天记录 */
        fun clearAll() {
            viewModelScope.launch {
                // 同上：正在生成时清空，回答落库同样会撞外键。
                stop()
                chatService.clearAll()
                newSession()
                _sessions.value = chatService.sessions()
            }
        }

        /** 界面状态 */
        data class UiState(
            /** 是否已配置 AI 服务 */
            val configured: Boolean = false,
            /** 当前模型的显示名（顶栏用；未配置时为空） */
            val modelLabel: String = "",
            /** 当前服务档案名（顶栏副标题用） */
            val providerLabel: String = "",
            /** 全部人格 + 默认指针（切换弹窗用） */
            val personaBook: AiPersonaBook = AiPersonaBook.INITIAL,
            /** 这个会话指定的人格 id；null = 跟随全局默认 */
            val sessionPersonaId: String? = null,
            /** 当前生效人格的显示名（顶栏用） */
            val personaLabel: String = "",
            /** 当前会话 */
            val sessionId: String? = null,
            /** 会话里的消息（**不含**正在流式的那条） */
            val messages: List<ChatMessageEntity> = emptyList(),
            /** 是否在等待模型 */
            val isBusy: Boolean = false,
            /** 错误信息（面向用户） */
            val error: String? = null,
            /** AI 不可用的原因（与失败区分：前者隐藏入口，后者提示重试） */
            val unavailable: String? = null,
            /** 最近一次回答的 token 用量；null = 服务端没给或还没问过 */
            val lastUsage: AiTokenUsage? = null,
            /** 最近一次回答发了几次请求（多步工具调用会 > 1） */
            val lastRounds: Int = 1,
            /**
             * 当前模型的上下文窗口（token）；null = 服务端没声明。
             *
             * 只用来算输入框下方那行「已占用上下文」的百分比。
             * 没声明时**不显示百分比**，也不猜一个值 ——
             * 猜小了会让用户在还很宽裕时就开新会话，猜大了则相反。
             */
            val contextWindow: Int? = null,
            /** 当前模型能不能读图；null = 服务端没声明（按「能」处理，不禁用入口） */
            val supportsVision: Boolean? = null,
            /**
             * 这一轮结束后的补充说明（不是错误）。
             *
             * 「推理过程有、正文空」「工具轮次用尽」这两类结局都没有完整答案，
             * 但也不是失败 —— 用一条独立提示告诉用户，而不是假装答完了。
             */
            val endNote: String? = null,
            /**
             * 需要还给用户的内容（输入框草稿）。
             *
             * 插话时输入框已经被清空（内容进了 `pendingSend`）。
             * 如果用户随即点「停止」，那条插话会被丢掉 ——
             * 用户体感是「输入了、点了发送、什么都没发生、内容没了」。
             * 所以停止时把内容还回来：宁可留在输入框让用户自己决定，
             * 也不能凭空消失。
             */
            val restoredDraft: String? = null,
        ) {
            /** 当前是否显示首屏空状态 */
            val isEmpty: Boolean get() = messages.isEmpty() && !isBusy

            /** 当前生效的人格（“跟随默认”时就是默认那份） */
            val activePersona: AiPersona get() = personaBook.resolve(sessionPersonaId)
        }

        companion object {
            /**
             * 正文为空、只有推理过程时的说明。
             *
             * 由 ViewModel 直接持有文案而不是界面取 stringResource：
             * 这条提示是状态的一部分（跟 endReason 绑定），
             * 界面读它时不需要再判断枚举 —— 也避免切换语言后枚举没重新翻译。
             */
            private const val END_NOTE_REASONING_ONLY = "模型把额度全花在思考上，没有生成正文。试试把思考强度调低，或再问一次。"
            private const val END_NOTE_MAX_STEPS = "AI 反复调用工具后已停止，这不是完整答案。可以基于已有信息继续追问。"

            /** 纯图片消息（用户只发了图、没打字）的会话标题占位 */
            private const val IMAGE_ONLY_LABEL = "图片"

            /**
             * 消息角色。
             *
             * 聊天记录里 `role` 列存的就是这三个值（见 ChatService 的 ROLE_*）。
             * 界面按角色分三种样式（用户右对齐 / 模型左对齐 / 工具描边卡），
             * 所以界面也要认这三个常量 —— 否则字符串散落在两处，改一处就漏一处。
             */
            const val ROLE_USER = "user"
            const val ROLE_ASSISTANT = "assistant"
            const val ROLE_TOOL = "tool"

            /**
             * 首屏给的示例问题。
             *
             * 硬编码中文：这个列表是**给用户看的按钮文案**，不是协议常量。
             * 英文界面下仍显示中文是已知的小瑕疵 —— 要修就得给每条示例问题配一个
             * 资源键（3 条 × 2 语言），为一个首屏装饰付出六条文案的维护成本不划算。
             * 真要国际化，应把整个示例问题列表改成由界面提供。
             */
            val SAMPLE_PROMPTS =
                listOf(
                    "资源柜里现在有哪些文件？",
                    "最近有没有导入失败的文件？",
                    "帮我看看应用日志里有没有报错",
                )
        }
    }
