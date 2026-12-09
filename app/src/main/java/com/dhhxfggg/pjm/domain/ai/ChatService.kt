package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.gate.PolicyGate
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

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
        private val searchStore: SearchSettingsStore,
        private val imageStore: ChatImageStore,
    ) {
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

        /** 某个会话指定的人格 id；null = 跟随全局默认 */
        suspend fun sessionPersonaId(sessionId: String): String? = chatDao.session(sessionId)?.personaId

        /** 给某个会话指定人格；传 null = 退回跟随全局默认 */
        suspend fun setSessionPersona(
            sessionId: String,
            personaId: String?,
        ) = chatDao.setSessionPersona(sessionId, personaId)

        /** 删除会话 */
        suspend fun deleteSession(sessionId: String) {
            // 先收图片文件名再删行：行删掉之后就查不出这个会话有哪些图了，
            // 那些文件会永远留在应用目录里。
            chatDao.imagePathsOf(sessionId).forEach(imageStore::delete)
            chatDao.deleteSession(sessionId)
        }

        /** 清空全部聊天记录 */
        suspend fun clearAll() {
            // 先删文件再删行：反过来的话行没了、文件名查不出，图片会永远留在目录里。
            imageStore.clearAll()
            chatDao.clearAllChat()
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
            onDelta: (String) -> Unit = {},
            onReset: () -> Unit = {},
        ): ChatResult {
            val messages = chatDao.messages(sessionId)
            val target =
                messages.firstOrNull { it.id == messageId }
                    ?: return ChatResult.Failed("找不到要重新生成的消息")
            // 往上找最近的一条用户消息：那就是这次的输入
            val userMessage =
                messages
                    .filter { it.id < target.id && it.role == ROLE_USER }
                    .lastOrNull() ?: return ChatResult.Failed("找不到对应的提问")
            // 用户消息还在库里（我们没删它），所以直接问，不再插一条。
            // 文本与图片都要显式带上：那条用户消息在库里记着自己的图，
            // 重生成要发的是**同一张**，而不是重新挑一张。
            val imageBytes = userMessage.imagePath?.let(imageStore::load)
            return ask(
                sessionId = sessionId,
                imageBytes = imageBytes,
                imageMimeType = imageBytes?.let { guessImageMime(it) },
                currentText = userMessage.content,
                // 历史只带到这条提问为止：否则模型会看到那次「不算数」的旧回答，
                // 于是开始给已有答案做补充，而不是重新回答。
                beforeId = target.id,
                // 新回答到手后才删旧尾巴，失败时旧回答原样保留。
                replaceFrom = target.id,
                onDelta = onDelta,
                onReset = onReset,
            )
        }

        /**
         * 发送一条用户消息并拿到 AI 回复。
         *
         * @param onDelta 流式增量回调；工具调用轮次里也会回调（模型可能边说边要工具）
         * @param onReset 清空界面上的流式缓冲：某轮正文之后紧跟工具提议时，
         *   那段正文不是最终答案，要撤掉重来，否则两段会连成一段。
         * @param onUserMessageStored 提问已落库的回调。
         *   **必须在开始请求之前调用**：界面要立刻显示这句提问，
         *   否则用户要等整段回答生成完才看到自己问了什么。
         *   是挂起函数：回调里要回读一次库，那本身就是挂起操作。
         */
        suspend fun send(
            sessionId: String,
            text: String,
            /** 随这条消息一起发出去的图片（原始字节）；null = 纯文字 */
            imageBytes: ByteArray? = null,
            /** 图片 MIME；有图时必须有值 */
            imageMimeType: String? = null,
            onDelta: (String) -> Unit = {},
            onReset: () -> Unit = {},
            onUserMessageStored: suspend (String) -> Unit = {},
        ): ChatResult {
            val now = System.currentTimeMillis()
            // 图片先落盘再写行：先写行后落盘的话，落盘失败会留下一条指向不存在文件的记录，
            // 界面每次渲染都要处理一次「读图返回 null」。
            val imagePath = imageBytes?.let(imageStore::save)
            chatDao.insertMessage(
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = ROLE_USER,
                    content = text,
                    createdAt = now,
                    // 图片落进应用私有目录、库里只存文件名：
                    // 界面给的相册 URI 只在本次进程内有效，不存的话
                    // 「重新生成」和重进应用后的历史都还原不出这张图。
                    imagePath = imagePath,
                ),
            )
            chatDao.touchSession(sessionId, now)
            // 落库之后、请求之前回读一次：此时界面上就有这句提问了。
            onUserMessageStored(sessionId)
            return ask(
                sessionId = sessionId,
                imageBytes = imageBytes,
                imageMimeType = imageMimeType,
                // 文本交给 ask：有图时它要与图合并，无图时它已在 history 里
                currentText = text,
                onDelta = onDelta,
                onReset = onReset,
            )
        }

        /**
         * 问一次模型。
         *
         * 与 [send] 的区别：**用户消息已经在库里了**。
         * 拆开是因为「重新生成」要复用同一段逻辑，但不能重复插入那条提问。
         *
         * @param beforeId 只用 id 小于它的历史（重新生成时把旧回答排除在外）
         * @param replaceFrom 非 0 时，新回答落库前先删掉这个 id 及其之后的旧消息。
         *   「先拿到新回答、再删旧的」是这里的顺序要点：反过来的话请求失败就直接丢数据。
         */
        private suspend fun ask(
            sessionId: String,
            imageBytes: ByteArray? = null,
            imageMimeType: String? = null,
            /** 本轮的用户提问；有图时要随图合并成同一条消息 */
            currentText: String? = null,
            beforeId: Long = 0L,
            replaceFrom: Long = 0L,
            onDelta: (String) -> Unit,
            onReset: () -> Unit,
        ): ChatResult {
            // 闸门只读设置页的动作类别开关：开=静默放行，关=拒绝。
            val gate = PolicyGate(policyStore.load())
            // 联网工具只在**真的配好了**的时候才出现在清单里。
            //
            // 不过滤的后果很具体：模型会看到一个 web_search，然后兴致勃勃地调用它，
            // 拿到「未配置」的报错，再换个说法重试 —— 用户看到的是「AI 说它在搜，
            // 但什么都搜不到」。工具清单里**不该出现一个必然失败的工具**。
            val searchUsable = searchStore.load().isUsable
            val toolsJson =
                toolRegistry.toolSpecsJson { tool ->
                    tool.actionClass != AiActionClass.SEARCH || searchUsable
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
                                imageBytes = if (round == 1) imageBytes else null,
                                imageMimeType = if (round == 1) imageMimeType else null,
                                currentText = if (round == 1) currentText else null,
                                beforeId = beforeId,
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
                            val envelope = runTool(call, gate)
                            // 看图工具会带回图片字节：暂存起来，下一轮请求随工具结果一起回喂。
                            // 图片字节不落库（本轮有效），只有文本回执照常写进历史。
                            pendingToolImages.addAll(envelope.images)
                            chatDao.insertMessage(
                                ChatMessageEntity(
                                    sessionId = sessionId,
                                    role = ROLE_TOOL,
                                    content = envelope.text,
                                    createdAt = System.currentTimeMillis(),
                                    toolName = call.name,
                                    // 原生 tool 消息要带调用标识 —— 回喂时靠它配对
                                    toolCallId = call.id.ifBlank { null },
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
            val final =
                provider.generateStreaming(
                    request = buildRequest(sessionId, streak, beforeId = beforeId),
                    onDelta = onDelta,
                    toolsJson = null,
                )
            return when (final) {
                is AiResult.Success ->
                    finish(
                        sessionId = sessionId,
                        raw = final.text,
                        endReason = AiEndReason.MAX_STEPS,
                        reasoning = final.reasoning,
                        usage = usageTotal + final.usage,
                        contextUsage = final.usage,
                        rounds = rounds + 1,
                        replaceFrom = replaceFrom,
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
        ): ChatResult {
            val content = raw.trim()
            if (content.isNotEmpty()) {
                chatDao.replaceMessagesFrom(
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
         */
        private suspend fun runTool(
            call: AiToolCall,
            gate: PolicyGate,
        ): ToolEnvelope {
            val tool = toolRegistry.byName(call.name)
            if (tool == null) {
                return ToolEnvelope.Error(
                    toolName = call.name,
                    message = "工具不存在",
                )
            }
            return when (val decision = gate.decide(tool)) {
                is PolicyGate.Decision.Allowed -> executeTool(call, tool)

                is PolicyGate.Decision.Rejected ->
                    ToolEnvelope.Denied(
                        toolName = call.name,
                        reason = decision.reason,
                    )
            }
        }

        /** 真正执行一个已获准的工具调用 */
        private suspend fun executeTool(
            call: AiToolCall,
            tool: com.dhhxfggg.pjm.domain.ai.tool.AiTool,
        ): ToolEnvelope {
            val args =
                runCatching {
                    Json.parseToJsonElement(call.arguments).jsonObject.toMap()
                }.getOrElse { emptyMap() }
            return runCatching {
                tool.execute(args)
            }.getOrElse { e ->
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
            imageBytes: ByteArray? = null,
            imageMimeType: String? = null,
            /** 本轮的用户提问；有图时它必须随图走**同一条**消息 */
            currentText: String? = null,
            /** 只用 id 小于它的历史；0 = 不限（重新生成时排除旧回答） */
            beforeId: Long = 0L,
            /**
             * 工具本轮取回的图片，作为一条独立的多模态 user 消息回喂。
             * 由调用方在工具执行后传入、发一次即清空 —— 本轮有效，不落库。
             */
            toolImages: List<ToolImage> = emptyList(),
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

            // 上下文管理：按**轮次**保留最近 N 轮，更早的压成一句摘要。
            val packed =
                ContextManager.pack(
                    items = rows,
                    // 用户消息开启新一轮
                    isNewRound = { it.role == ROLE_USER },
                    summarize = { row -> row.toSummaryLine() },
                )

            val messages =
                buildList {
                    // 摘要走 user 角色：它是「我们之前聊过什么」的转述，
                    // 不是工具输出 —— 工具输出绝不能进摘要，
                    // 否则等于把工具结果降级成用户的话，又开了注入的口子。
                    packed.summary?.let {
                        add(AiMessage(role = AiTurn.ROLE_USER, content = it))
                    }
                    packed.items.forEach { add(it.toMessage()) }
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

            return AiRequest(
                task = AiTask.QA,
                prompt = PersonaComposer.compose(base, persona),
                history = messages,
                // 本轮提问：**有图时必须随图一起走**，见下方 inputImage 的说明。
                // 无图时留空 —— 这条消息已经在 history 里了，再设一次会重复。
                inputText = currentText?.takeIf { imageBytes != null },
                // 图片走**单独的字段**，不塞进 history：
                // 它是「这一轮的输入」，回喂历史时不需要重复带上那张图
                // （多模态图片很贵，而且模型已经看过并写进了回答）。
                inputImage = imageBytes,
                inputMimeType = imageMimeType,
            )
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

    /** 出错 */
    ERROR,

    /** 用户取消 */
    CANCELLED,
}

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
 */
fun ChatMessageEntity.toMessage(): AiMessage =
    AiMessage(
        role = role,
        content = content,
        toolCallId = toolCallId,
        // 工具名要带上：装配请求时靠它给合成的 assistant tool_calls 填 function 名
        toolName = toolName,
    )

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
