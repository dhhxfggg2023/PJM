package com.dhhxfggg.pjm.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.AiEndReason
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.OutgoingAttachment
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestService
import com.dhhxfggg.pjm.domain.ai.memory.MemoryConsolidator
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.mood.MoodAnalyzer
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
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
import java.util.concurrent.atomic.AtomicLong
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
        private val fileDao: FileDao,
        private val digestService: SessionDigestService,
        private val memoryStore: MemoryStore,
        private val moodAnalyzer: MoodAnalyzer,
        private val consolidator: MemoryConsolidator,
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
            chatService.respondToApproval(
                approved = approved,
                rememberForSession = rememberForSession,
                sessionId = _state.value.sessionId,
            )
        }

        /** 流式缓冲：攒够了再发布 */
        private val buffer = StreamingBuffer()

        /** 当前这次请求的协程，取消生成靠它 */
        private var sendJob: Job? = null

        /** 当前会话回读协程；切换/新建会话时取消旧的，防止迟到结果覆盖新会话。 */
        private var sessionLoadJob: Job? = null

        /** 会话回读代次：每次切换/新建/删除/清空递增，挂起返回后据此丢弃过期结果。 */
        private val sessionLoadToken = AtomicLong(0L)

        private fun cancelSessionLoad(): Long {
            sessionLoadJob?.cancel()
            sessionLoadJob = null
            return sessionLoadToken.incrementAndGet()
        }

        /**
         * 当前轮次的标识。
         *
         * 取消/切换会话后，网络线程上可能还有迟到或正在发布的增量回调：
         * 回调先比对标识，过期轮次的增量一律丢弃，不能写进新会话的流式气泡。
         */
        @Volatile
        private var activeRoundToken: Long = 0L

        /**
         * 插话：生成中用户又发的一条。只保留最新一条 —— 后来的插话覆盖前面的，
         * 避免堆一队列让用户在取消后连吃好几个旧问题。
         */
        private data class PendingSend(
            val text: String,
            val attachments: List<OutgoingAttachment>,
        )

        private var pendingSend: PendingSend? = null

        /**
         * 当前这一轮属于哪个会话。
         *
         * 只管「被取消后刷新哪个会话的列表」——**回滚不归这里**：
         * 删掉这一轮已落库的提问与工具回执是 [ChatService.send] 的职责
         * （它在插库的同一段代码里拿得到 id，见那里的 catch）。
         */
        private var currentRoundSessionId: String? = null

        init {
            refresh()
            // 记忆总开关是热流：用户在设置里打开它之后，聊天页的「记住这条」
            // 应当立刻出现，不用退出重进。
            viewModelScope.launch {
                memoryStore.settings.collect { settings ->
                    _state.update { it.copy(memoryEnabled = settings.masterEnabled) }
                }
            }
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
                val token = sessionLoadToken.get()
                _state.update {
                    if (sessionLoadToken.get() != token) return@update it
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
                        // 还没有会话时，用户已选的人格只暂存在状态里；数据库里没有行可读，
                        // 不能用 overrideId=null 覆盖它。
                        sessionPersonaId = if (sessionId == null) it.sessionPersonaId else overrideId,
                        personaLabel = personaLabelOf(book, if (sessionId == null) it.sessionPersonaId else overrideId),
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
            // 切会话先结束正在生成的那一轮：否则旧会话的增量会显示在新会话里，
            // 旧轮结束时还会把新会话的消息列表覆盖回旧会话。
            abortRoundForSessionSwitch()
            val token = cancelSessionLoad()
            sessionLoadJob =
                viewModelScope.launch {
                    val messages = chatService.messages(sessionId)
                    // 会话自己的人格要一起读出来：顶栏与切换弹窗都靠它。
                    val overrideId = chatService.sessionPersonaId(sessionId)
                    val book = personaStore.load()
                    if (sessionLoadToken.get() != token) return@launch
                    // 「上一次用量」要从历史里恢复，不能只留在内存里。
                    // 取最后一条带用量的助手消息：工具回执、用户消息都不带 token。
                    val lastUsageMsg =
                        messages.lastOrNull {
                            it.role == ROLE_ASSISTANT && (it.promptTokens > 0 || it.completionTokens > 0)
                        }
                    if (sessionLoadToken.get() != token) return@launch
                    _state.update {
                        it.copy(
                            sessionId = sessionId,
                            messages = messages,
                            error = null,
                            unavailable = null,
                            endNote = null,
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
                            // 语气判断属于上一段对话：换会话后不能沿用
                            detectedMood = null,
                        )
                    }
                    refreshAttachments(sessionId)
                    if (sessionLoadToken.get() == token) clearStreaming()
                }
        }

        /** 新建会话并进入 */
        fun newSession() {
            abortRoundForSessionSwitch()
            cancelSessionLoad()
            _state.update {
                it.copy(
                    sessionId = null,
                    messages = emptyList(),
                    error = null,
                    unavailable = null,
                    endNote = null,
                    // 新会话没有任何历史 → 用量与轮数必须一起归零。
                    // 留着上一个会话的数字会让「上下文占用」继续显示旧值，
                    // 而那正好是判断「要不要开新会话」的依据 —— 它必须是新的。
                    lastUsage = null,
                    lastRounds = 1,
                    // 新会话继承「跟随默认」：人格是有上下文的，
                    // 上一个对话选的临时人格不该自动带到下一个话题里。
                    sessionPersonaId = null,
                    personaLabel = personaLabelOf(it.personaBook, null),
                    detectedMood = null,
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
            attachments: List<OutgoingAttachment> = emptyList(),
        ) {
            val trimmed = text.trim()
            // 只发附件不写字也是合法请求，所以判定条件是「有字或有附件」。
            // 两者都空时直接返回 —— 那是误触。
            if (trimmed.isEmpty() && attachments.isEmpty()) return

            // 插话：生成中又发了一条 —— 记住最新这条，取消当前这轮，
            // 等它真正退出后由收尾逻辑消费这条插话。
            if (sendJob?.isActive == true || _state.value.isBusy) {
                pendingSend = PendingSend(trimmed, attachments)
                sendJob?.cancel()
                return
            }
            launchRound(trimmed, attachments)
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
            attachments: List<OutgoingAttachment>,
        ) {
            _state.update { it.copy(isBusy = true, error = null, unavailable = null, endNote = null) }
            buffer.reset()
            _streaming.value = ""
            currentRoundSessionId = null
            val token = ++activeRoundToken

            val job =
                viewModelScope.launch {
                    // 先把用户消息显示出来：会话 id 可能还没有
                    var sessionId = _state.value.sessionId
                    if (sessionId == null) {
                        // 只发附件不写字的消息没有标题可言 —— 否则会话列表里
                        // 会出现一堆空白标题，用户完全分不清哪个是哪个。
                        val created = chatService.createSession(trimmed.ifBlank { attachmentTitle(attachments) })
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
                            attachments = attachments,
                            // 窗口随模型走：涨了能多带几轮，降了要提前压掉旧轮，
                            // 否则会撞服务端的 400（用户只看到「请求被拒绝」）。
                            contextWindow = _state.value.contextWindow,
                            // 不在这里同步等心情：先把提问落库并显示，ChatService
                            // 在 onUserMessageStored 之后再执行这个挂起块。
                            mood = null,
                            moodProvider = {
                                try {
                                    moodAnalyzer.analyze(sessionId, trimmed)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    null
                                }?.also { detected ->
                                    if (activeRoundToken == token) {
                                        _state.update { it.copy(detectedMood = detected) }
                                    }
                                }
                            },
                            onDelta = deltaLoop@{ delta ->
                                if (activeRoundToken != token) return@deltaLoop
                                buffer.append(delta)
                                publishIfDue()
                            },
                            // 模型要先调工具再回答时，撤掉上一段正文重来
                            onReset = {
                                if (activeRoundToken == token) {
                                    buffer.reset()
                                    _streaming.value = ""
                                }
                            },
                            // 提问落库后立刻回读，让这句话马上出现在界面上。
                            onUserMessageStored = { storedSessionId, _ ->
                                if (activeRoundToken == token && _state.value.sessionId == storedSessionId) {
                                    refreshMessages(storedSessionId)
                                }
                            },
                        )
                    // 已经切走会话或点过停止：迟到回来的结果不能再落到当前界面。
                    if (activeRoundToken != token) return@launch
                    // 走到这里说明请求正常完成（没被取消）：落结果。
                    flushStreaming()
                    applyResult(result, sessionId)
                    _sessions.value = chatService.sessions()
                    // 长对话的摘要：不阻塞这一轮，失败也只影响「下一轮还是老摘要」。
                    // 放在 send 之后而不是 ChatService 里，是为了让「什么时候花这笔钱」
                    // 有一个明确的所有者 —— 答案是「一轮成功回答之后」。
                    viewModelScope.launch { digestService.maybeDigest(sessionId) }
                    // 记忆候选：与摘要各自独立地判断「够不够、开没开」。
                    // 它只往待确认队列里放，不写记忆库 —— 见 MemoryConsolidator。
                    viewModelScope.launch { consolidator.maybeExtract(sessionId) }
                }
            sendJob = job
            job.invokeOnCompletion { cause ->
                // 收尾与消费插话在同一个协程里串行，保证「先回滚完再发下一条」。
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    // 新的一轮已经接管状态：旧轮不能清掉新轮的 isBusy / 流式内容。
                    if (sendJob !== job) return@launch
                    // 被取消：已落库的提问与工具回执由 ChatService 删掉
                    // （它在插库那一层就知道 id，见 `ChatService.send` 的 catch）。
                    // 界面这边只负责把列表刷新回真实状态 —— 不刷新的话，
                    // 屏幕上还挂着一条已经被删掉的提问，用户重进会话才发现它没了。
                    if (cause is CancellationException) {
                        // 切走会话时 currentRoundSessionId 已被清空，这里不会把旧会话的消息写回来。
                        currentRoundSessionId
                            ?.takeIf { it == _state.value.sessionId }
                            ?.let { refreshMessages(it) }
                        clearStreaming()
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
         * - 被取消时这一轮已经被 ChatService 删干净了，没有结果可落。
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
            refreshAttachments(sessionId)
        }

        /**
         * 回读会话里的附件并**一次性解析**成界面能直接用的形状。
         *
         * 三件事各做一次：查附件（一条 join）、批量查库内文件（一条 IN）、
         * 对本地附件做 stat（只有聊天自己存的那几份）。都与资源柜规模无关 ——
         * 库里有几万个文件不影响这里，因为只用到了消息里出现过的路径。
         */
        private suspend fun refreshAttachments(sessionId: String) {
            val byMessage = chatService.attachmentsOf(sessionId)
            if (_state.value.sessionId != sessionId) return
            if (byMessage.isEmpty()) {
                _state.update { it.copy(attachments = emptyMap()) }
                return
            }
            val resolved =
                withContext(Dispatchers.IO) {
                    val paths =
                        byMessage.values
                            .asSequence()
                            .flatten()
                            .mapNotNull { it.relativePath }
                            .toList()
                    val cabinet =
                        if (paths.isEmpty()) {
                            emptyMap()
                        } else {
                            runCatching { fileDao.getFilesByPaths(paths) }
                                .getOrDefault(emptyList())
                                .associateBy { it.relativePath }
                        }
                    byMessage.mapValues { (_, list) ->
                        list.map { att ->
                            AttachmentUi(
                                model = att,
                                cabinetFile = att.relativePath?.let(cabinet::get),
                                localFile = att.localName?.let(chatService::localAttachmentFile),
                            )
                        }
                    }
                }
            _state.update { it.copy(attachments = resolved) }
        }

        /**
         * 读一张聊天附图（v27 之前的消息）。
         *
         * 新消息的附件已经由 [refreshAttachments] 解析成文件，
         * 这个入口只服务历史行与「重新生成」那条路径。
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
                                    AiEndReason.TRUNCATED -> END_NOTE_TRUNCATED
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
                    // 失败时保留半截流式内容；缓冲已空（工具轮重置后失败）则清残留并刷新回库里的真实状态。
                    if (_streaming.value.isEmpty()) clearStreaming()
                    if (_streaming.value.isEmpty()) refreshMessages(sessionId)
                    _state.update { it.copy(error = result.message, unavailable = null, endNote = null) }
                }
            }
        }

        /**
         * 把这条回答记进长期记忆：先给一份可编辑的草稿。
         *
         * ### 为什么要编辑一步，而不是点了就存
         * 回答动辄几百字，而一条记忆的上限是 [MemoryEntry.MAX_TEXT_CHARS] 字。
         * 直接截前 160 字存进去，多半会存成半句话；而让用户改一眼的成本很低，
         * 存下来的却是他自己认可的那一句。
         *
         * @return false 表示记忆没开（按钮本来也不该出现）
         */
        fun offerRemember(text: String): Boolean {
            if (!_state.value.memoryEnabled) return false
            val draft = text.trim().take(MemoryEntry.MAX_TEXT_CHARS)
            if (draft.isEmpty()) return false
            _state.update { it.copy(memoryDraft = draft) }
            return true
        }

        fun cancelRemember() {
            _state.update { it.copy(memoryDraft = null) }
        }

        /** 确认存入；空内容不写（记忆库里没有「空条目」这种东西） */
        fun saveRemember(text: String) {
            val trimmed = text.trim().take(MemoryEntry.MAX_TEXT_CHARS)
            _state.update { it.copy(memoryDraft = null) }
            if (trimmed.isEmpty()) return
            viewModelScope.launch { runCatching { memoryStore.addEntry(trimmed) } }
        }

        /** 清除这次判断；下一条消息会重新判断 */
        fun clearMood() {
            _state.update { it.copy(detectedMood = null) }
        }

        /** 当前判断是否还在有效期内；过期就地清掉，避免旧判断一直挂着 */
        private fun freshMood(now: Long = System.currentTimeMillis()): MoodState? {
            val mood = _state.value.detectedMood ?: return null
            if (mood.isFresh(now)) return mood
            _state.update { it.copy(detectedMood = null) }
            return null
        }

        fun regenerate(messageId: Long) {
            val sessionId = _state.value.sessionId ?: return
            if (sendJob?.isActive == true || _state.value.isBusy) return
            currentRoundSessionId = null
            val token = ++activeRoundToken
            val job =
                viewModelScope.launch {
                    _state.update { it.copy(isBusy = true, error = null, unavailable = null) }
                    buffer.reset()
                    _streaming.value = ""
                    val result =
                        chatService.regenerate(
                            sessionId = sessionId,
                            messageId = messageId,
                            contextWindow = _state.value.contextWindow,
                            mood = freshMood(),
                            onDelta = deltaLoop@{ delta ->
                                if (activeRoundToken != token) return@deltaLoop
                                buffer.append(delta)
                                publishIfDue()
                            },
                            onReset = {
                                if (activeRoundToken == token) {
                                    buffer.reset()
                                    _streaming.value = ""
                                }
                            },
                        )
                    if (activeRoundToken != token) return@launch
                    flushStreaming()
                    applyResult(result, sessionId)
                    _sessions.value = chatService.sessions()
                }
            sendJob = job
            job.invokeOnCompletion { cause ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    if (sendJob !== job) return@launch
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
            // 先作废旧轮的增量回调：取消是异步的，网络线程可能还会送来最后一小段。
            activeRoundToken++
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
         * 切换/新建会话前结束当前生成。
         *
         * 不能只改 `sessionId`：旧轮还在跑时，流式增量、`isBusy` 与收尾时的
         * `refreshMessages(旧会话)` 都会写进新会话。
         */
        private fun abortRoundForSessionSwitch() {
            stop()
            currentRoundSessionId = null
            _state.update { it.copy(isBusy = false) }
            clearStreaming()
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
         * 当前一轮收尾后，串行消费排着的插话（回滚已完成） */
        private fun drainPendingSync() {
            val next = pendingSend ?: return
            pendingSend = null
            launchRound(next.text, next.attachments)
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

        /** 停掉当前生成并等取消回滚真正退出（stop 只 cancel，不等收尾会与删库并发）。 */
        private suspend fun stopAndAwait() = stop().also { sendJob?.join() }

        /** 删除会话 */
        fun deleteSession(sessionId: String) {
            viewModelScope.launch {
                if (_state.value.sessionId == sessionId || currentRoundSessionId == sessionId) stopAndAwait()
                chatService.deleteSession(sessionId)
                if (_state.value.sessionId == sessionId) newSession()
                _sessions.value = chatService.sessions()
            }
        }

        /** 清空全部聊天记录 */
        fun clearAll() {
            viewModelScope.launch {
                stopAndAwait()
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
            /**
             * 消息附件：消息 id → 已解析好的附件（库内文件实体 / 本地文件都已取到）。
             *
             * 与 [messages] 分开存，是因为两者的生命周期不同：
             * 消息是整段回读的，附件是**跟着消息一起回读但按需解析**的。
             * 合成一个类型会让「没有附件的消息」也背上一次解析开销。
             */
            val attachments: Map<Long, List<AttachmentUi>> = emptyMap(),
            /**
             * 长期记忆总开关。
             *
             * 关着时「记住这条」**不显示** —— 不是点了没反应。
             * 一个关掉了的功能还留着一个按钮，用户只会以为它坏了。
             */
            val memoryEnabled: Boolean = false,
            /** AI 对当前语气的判断；null = 没有可用判断 */
            val detectedMood: MoodState? = null,
            /** 「记住这条」正在编辑的草稿；null = 没有弹窗 */
            val memoryDraft: String? = null,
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
            private const val END_NOTE_TRUNCATED = "网络中断，这条回答没有写完，下面只是收到的那一部分。可以重新生成。"

            /**
             * 只发附件、没打字时的会话标题。
             *
             * 用**附件名**而不是「图片」这种类型词：会话列表里连着几个
             * 「图片 / 图片 / 图片」，用户完全分不清哪个是哪个。
             * 多个附件时取第一个的名字加个「等 N 个」。
             */
            private fun attachmentTitle(attachments: List<OutgoingAttachment>): String {
                val first =
                    attachments.firstOrNull()?.displayName?.takeIf { it.isNotBlank() }
                        ?: return "附件"
                return if (attachments.size > 1) "$first 等 ${attachments.size} 个" else first
            }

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
             * 首屏示例问题 —— **已删除**。
             *
             * 用户明确要求：不要再出现「教我怎么问」的东西。空对话不铺示例，
             * 输入框本身就是唯一的引导。
             */
        }
    }
