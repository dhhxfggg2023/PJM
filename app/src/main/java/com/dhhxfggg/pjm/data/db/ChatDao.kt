package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity

/**
 * 聊天记录的数据访问。
 *
 * 会话列表按 updatedAt 倒序 —— 最近聊的排前面。
 */
@Dao
interface ChatDao {
    /** 会话列表（不含已归档） */
    @Query("SELECT * FROM chat_sessions WHERE archived = 0 ORDER BY updatedAt DESC")
    suspend fun sessions(): List<ChatSessionEntity>

    /** 全部会话（含已归档） */
    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC")
    suspend fun allSessions(): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_sessions WHERE id = :id")
    suspend fun session(id: String): ChatSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: ChatSessionEntity)

    @Query("UPDATE chat_sessions SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateSessionTitle(
        id: String,
        title: String,
        updatedAt: Long,
    )

    @Query("UPDATE chat_sessions SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchSession(
        id: String,
        updatedAt: Long,
    )

    @Query("UPDATE chat_sessions SET archived = :archived WHERE id = :id")
    suspend fun setArchived(
        id: String,
        archived: Boolean,
    )

    /**
     * 指定/清除单个会话的人格。
     *
     * 传 null 表示「跟随全局默认」—— 不是「删掉这个人格」：
     * 用户在某次对话里试过别的人格后想退回去，靠的就是这个 null。
     */
    @Query("UPDATE chat_sessions SET personaId = :personaId WHERE id = :id")
    suspend fun setSessionPersona(
        id: String,
        personaId: String?,
    )

    /** 删除会话；消息由外键 CASCADE 一并删除 */
    @Query("DELETE FROM chat_sessions WHERE id = :id")
    suspend fun deleteSession(id: String)

    @Insert
    suspend fun insertMessage(message: ChatMessageEntity): Long

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY id ASC")
    suspend fun messages(sessionId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY id ASC LIMIT :limit")
    suspend fun recentMessages(
        sessionId: String,
        limit: Int,
    ): List<ChatMessageEntity>

    /** 删掉某条消息及其之后的消息（重新生成用） */
    @Query("DELETE FROM chat_messages WHERE sessionId = :sessionId AND id >= :fromId")
    suspend fun deleteMessagesFrom(
        sessionId: String,
        fromId: Long,
    )

    /** 清空全部聊天记录（一键清除用） */
    @Query("DELETE FROM chat_messages")
    suspend fun clearMessages()

    @Query("DELETE FROM chat_sessions")
    suspend fun clearSessions()
}
