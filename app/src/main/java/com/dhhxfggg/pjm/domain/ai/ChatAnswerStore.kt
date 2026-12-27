package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope

/**
 * 把一轮 AI 回答落库：正文、推理、用量、工具附件的持久化与替换清理。
 *
 * 从 ChatService 拆出；ChatService 负责编排，本类负责回答落库这一唯一写入路径。
 */
internal class ChatAnswerStore(
    private val chatDao: ChatDao,
    private val attachmentStore: ChatAttachmentStore,
    private val imageStore: ChatImageStore,
) {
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
    suspend fun finish(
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
    ): ChatService.ChatResult {
        // 截断的回答在正文末尾留一条标记：**落库之后**它还在。
        // endNote 只是这一次的提示（界面状态），重开会话就没了，
        // 而截断这件事必须跟着这条回答走 —— 否则历史里一条停在半句话的回答
        // 与正常回答完全一样。
        // 网关把思考放在正文 <think>…</think> 里时，落库前就把思考段拆出来：
        // 否则库里正文是含标签的整段原文，下一轮请求会把思考草稿当作正式回答回喂，
        // 而纯思考无正文的回答也不会走下面的 REASONING_ONLY 分支。
        val split = splitThinkTags(raw)
        val visible = withTruncationMark(split.body, endReason).trim()
        val mergedReasoning =
            listOfNotNull(split.reasoning, reasoning?.trim()?.takeIf { it.isNotEmpty() })
                .distinct()
                .joinToString("\n\n")
                .takeIf { it.isNotEmpty() }
        val content = visible
        if (content.isNotEmpty()) {
            val replaced = replacedLocalFiles(sessionId, replaceFrom)
            chatDao.replaceMessagesFromWithAttachments(
                sessionId = sessionId,
                fromId = replaceFrom,
                message =
                    ChatMessageEntity(
                        sessionId = sessionId,
                        role = ChatService.ROLE_ASSISTANT,
                        content = content,
                        createdAt = System.currentTimeMillis(),
                        // 推理过程单独存：它是模型的内部草稿，
                        // 界面上折叠显示，且**不回喂给模型**。
                        reasoning = mergedReasoning,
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
            deleteReplacedLocalFiles(replaced)
        } else {
            // ### 正文为空但**有**推理过程
            // 推理模型把额度全花在思考上时会走到这里：思考有内容、正文是空的。
            // 这时返回 Success("") 不行：界面既没有回答也没有报错，
            // 用户看到的是「问了一句，什么都没有」。
            //
            // 这不是失败（服务端确实回了 200），也不能算完成。
            // 把思考过程落库并明确标记成「只想到一半」，
            // 让用户至少能看到模型想了什么，也知道该重试或换档位。
            val draft = mergedReasoning.orEmpty()
            if (draft.isNotEmpty()) {
                val replaced = replacedLocalFiles(sessionId, replaceFrom)
                chatDao.replaceMessagesFrom(
                    sessionId = sessionId,
                    fromId = replaceFrom,
                    message =
                        ChatMessageEntity(
                            sessionId = sessionId,
                            role = ChatService.ROLE_ASSISTANT,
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
                deleteReplacedLocalFiles(replaced)
                chatDao.touchSession(sessionId, System.currentTimeMillis())
                return ChatService.ChatResult.Success(
                    text = NO_ANSWER_PLACEHOLDER,
                    endReason = AiEndReason.REASONING_ONLY,
                    usage = usage,
                    contextUsage = contextUsage,
                    rounds = rounds,
                )
            }
            // 正文与推理都空：这时**不能**删旧回答。
            // 旧回答是上一次的成果，而这次什么都没换来 —— 保留它，只报失败。
            return ChatService.ChatResult.Failed(AiFailureMessages.str(R.string.ai_err_empty_response))
        }
        chatDao.touchSession(sessionId, System.currentTimeMillis())
        return ChatService.ChatResult.Success(content, endReason, usage = usage, contextUsage = contextUsage, rounds = rounds)
    }

    /**
     * 重新生成会替换掉旧回答（以及它之后的工具行）。旧回答如果带着本地附件，
     * 消息行随 CASCADE 删掉后就再也查不到文件名，这些字节会永远留在应用目录里。
     * 删行之前先把文件名取出来，删行之后再清理磁盘。
     */
    private suspend fun replacedLocalFiles(
        sessionId: String,
        fromId: Long,
    ): Pair<List<String>, List<String>> {
        if (fromId <= 0L) return emptyList<String>() to emptyList()
        val attachments = runCatching { chatDao.localNamesFrom(sessionId, fromId) }.getOrDefault(emptyList())
        val images = runCatching { chatDao.imagePathsFrom(sessionId, fromId) }.getOrDefault(emptyList())
        return attachments to images
    }

    private fun deleteReplacedLocalFiles(replaced: Pair<List<String>, List<String>>) {
        replaced.first.forEach { name ->
            attachmentStore.delete(name)
            imageStore.delete(name)
        }
        replaced.second.forEach(imageStore::delete)
    }

    /**
     * 连续工具调用后模型未给文字总结时的兜底正文。
     * 取本轮已落库的工具回执，去掉内部边界标记，避免用户看到原始协议文本。
     */
    suspend fun toolFallbackText(
        sessionId: String,
        beforeId: Long,
    ): String {
        val receipts =
            chatDao
                .messages(sessionId)
                .filter { it.id > beforeId && it.role == ChatService.ROLE_TOOL && it.content.isNotBlank() }
        if (receipts.isEmpty()) return ""
        return receipts
            .joinToString("\n\n") { it.content.trim() }
            .replace(ToolEnvelope.BEGIN_MARKER, "")
            .replace(ToolEnvelope.END_MARKER, "")
            .trim()
    }
}
