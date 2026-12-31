package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.ToolStreamEvent
import com.dhhxfggg.pjm.domain.util.UiText
import com.dhhxfggg.pjm.ui.component.PluginCredentialPromptHost
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.AttachmentUi
import com.dhhxfggg.pjm.ui.viewmodel.ChatEndNote
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel

/**
 * 聊天消息流 `LazyColumn`（从 `ChatScreen` 拆出，O11）。
 *
 * 拆出来不只为了类大小：把气泡列表关进独立 Composable 后，输入框每敲一个字、
 * 顶部状态变化都不会连带进入这里的重启作用域；配合提升后的稳定回调与
 * `@Immutable` 消息模型，未变化的气泡整行跳过重组。
 */
@Composable
internal fun ChatMessageList(
    messages: List<ChatMessageEntity>,
    attachments: Map<Long, List<AttachmentUi>>,
    memoryEnabled: Boolean,
    isBusy: Boolean,
    error: UiText?,
    endNote: ChatEndNote?,
    sessionId: String?,
    streaming: String,
    liveReasoning: String,
    liveToolEvents: List<ToolStreamEvent>,
    pendingApproval: ChatService.ApprovalRequest?,
    iconPack: IconPack,
    audio: ChatAudioController,
    listState: LazyListState,
    atBottom: Boolean,
    imeVisible: Boolean,
    viewModel: ChatViewModel,
    onOpenAttachment: (AttachmentUi) -> Unit,
) {
    val copyCode = rememberCopyAction()
    // 连续同名工具回执 + 思考过程合成一条 RoundProcess 摘要行，避免一屏都是折叠壳。
    val displayItems = remember(messages) { groupToolRuns(messages) }
    // 只有最后一条回答可重新生成（服务层语义为替换到末尾）。
    val lastAssistantId =
        remember(messages) {
            messages.lastOrNull { it.role == ChatViewModel.ROLE_ASSISTANT }?.id
        }
    // 回调只建一次（O11）：捕获 viewModel 与局部 state 引用，跨重组实例不变。
    val onLoadChatImage = remember(viewModel) { viewModel::imageOf }
    val onRegenerateMessage = remember(viewModel) { viewModel::regenerate }
    val onRememberText =
        remember(viewModel) {
            { text: String ->
                viewModel.offerRemember(text)
                Unit
            }
        }
    val onOpenAttachmentPreview by rememberUpdatedState(onOpenAttachment)
    val onApprove = remember(viewModel) { { viewModel.respondToApproval(true) } }
    val onApproveForSession = remember(viewModel) { { viewModel.respondToApproval(true, rememberForSession = true) } }
    val onReject = remember(viewModel) { { viewModel.respondToApproval(false) } }
    // 插件回执里若带 missingCredentialHost，弹掩码输入框直接加密保存；明文不进聊天记录。
    val toolMessages = remember(messages) { messages.filter { it.role == ChatViewModel.ROLE_TOOL }.map { it.content } }
    PluginCredentialPromptHost(
        toolMessages = toolMessages,
        onNotice = {
            com.dhhxfggg.pjm.domain.util.AppNoticeBus
                .info(title = it)
        },
    )

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.ScreenGutter),
        contentPadding =
            PaddingValues(
                top = 12.dp,
                bottom = if (!atBottom && !imeVisible) 64.dp else 12.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(PjmSpacing.Compact),
    ) {
        items(
            items = displayItems,
            key = { it.key },
            contentType = { it.contentType },
        ) { item ->
            when (item) {
                is ChatDisplayItem.Single ->
                    MessageBubble(
                        message = item.message,
                        iconPack = iconPack,
                        hideReasoning = item.hideReasoning,
                        onRegenerate = if (item.message.id == lastAssistantId) onRegenerateMessage else null,
                        onRemember = if (memoryEnabled) onRememberText else null,
                        onCopyCode = copyCode,
                        onLoadImage = onLoadChatImage,
                        attachments = attachments[item.message.id].orEmpty(),
                        audio = audio,
                        onOpenAttachment = onOpenAttachmentPreview,
                    )

                is ChatDisplayItem.RoundProcess ->
                    RoundProcessBlock(
                        item = item,
                        iconPack = iconPack,
                    )
            }
        }
        if (streaming.isNotEmpty()) {
            item(key = "streaming", contentType = "streaming") {
                StreamingBubble(text = streaming, iconPack = iconPack, onCopyCode = copyCode)
            }
        }
        if (isBusy && (liveReasoning.isNotBlank() || liveToolEvents.isNotEmpty())) {
            item(key = "live_process", contentType = "live_process") {
                LiveProcessBlock(
                    reasoning = liveReasoning,
                    events = liveToolEvents,
                    iconPack = iconPack,
                )
            }
        }
        if (isBusy && streaming.isEmpty()) {
            item(key = "thinking", contentType = "thinking") { ThinkingBubble() }
        }
        error?.let { err ->
            item(key = "error", contentType = "error") {
                ErrorRow(error = err.asString(), iconPack = iconPack)
            }
        }
        endNote?.let { note ->
            item(key = "end_note", contentType = "end_note") {
                EndNoteRow(note = stringResource(note.titleRes))
            }
        }
        pendingApproval?.takeIf { it.sessionId == sessionId }?.let { request ->
            item(key = "approval", contentType = "approval") {
                ApprovalCard(
                    request = request,
                    onApprove = onApprove,
                    onApproveForSession = onApproveForSession,
                    onReject = onReject,
                )
            }
        }
    }
}
