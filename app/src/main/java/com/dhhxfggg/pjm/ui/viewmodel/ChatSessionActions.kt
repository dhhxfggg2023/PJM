package com.dhhxfggg.pjm.ui.viewmodel

import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.ChatSessionControls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** 会话置顶 / 分组动作：独立持有 [ChatSessionControls] 与列表状态，避免膨胀 [ChatViewModel]。 */
class ChatSessionActions(
    private val controls: ChatSessionControls,
    private val scope: CoroutineScope,
    private val sessions: MutableStateFlow<List<ChatSessionEntity>>,
    private val reload: suspend () -> List<ChatSessionEntity>,
) {
    fun setSessionPinned(
        sessionId: String,
        pinned: Boolean,
    ) = scope.launch {
        controls.setSessionPinned(sessionId, pinned)
        sessions.value = reload()
    }

    fun setSessionGroup(
        sessionId: String,
        groupName: String?,
    ) = scope.launch {
        controls.setSessionGroup(sessionId, groupName)
        sessions.value = reload()
    }
}
