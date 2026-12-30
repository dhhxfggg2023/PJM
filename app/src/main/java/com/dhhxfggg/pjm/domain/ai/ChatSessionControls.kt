package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatSessionEntity

/** 会话置顶 / 分组 / 搜索的绑定集合，持有与主服务相同的 DAO。 */
class ChatSessionControls(
    private val chatDao: ChatDao,
) {
    suspend fun setSessionPinned(
        sessionId: String,
        pinned: Boolean,
    ) = chatDao.setPinned(sessionId, pinned)

    suspend fun setSessionGroup(
        sessionId: String,
        groupName: String?,
    ) = chatDao.setGroupName(sessionId, groupName)

    suspend fun searchSessions(query: String): List<ChatSessionEntity> = chatDao.searchSessions(query)
}
