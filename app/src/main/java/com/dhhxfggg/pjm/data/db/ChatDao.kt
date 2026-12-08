package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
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

    /**
     * 最近 [limit] 条消息，**按时间倒序**返回。
     *
     * ### 为什么是倒序取
     * `ORDER BY id ASC LIMIT n` 取到的是**最早**的 n 条：会话一旦超过 n 条，
     * 刚发出的那句提问就不在结果里了 —— 模型收不到本轮问题，只会顺着很久以前的
     * 话题继续聊，而界面上一切正常，看不出少了什么。
     *
     * 倒序取才是「最近」。调用方拿到后要 [asReversed] 成正序再装配请求，
     * 因为消息顺序对模型是有意义的。
     */
    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY id DESC LIMIT :limit")
    suspend fun latestMessages(
        sessionId: String,
        limit: Int,
    ): List<ChatMessageEntity>

    /** 删掉某条消息及其之后的消息 */
    @Query("DELETE FROM chat_messages WHERE sessionId = :sessionId AND id >= :fromId")
    suspend fun deleteMessagesFrom(
        sessionId: String,
        fromId: Long,
    )

    /**
     * 用 [message] 替换掉 [fromId] 及其之后的旧消息（重新生成用）。
     *
     * ### 为什么必须是事务
     * 删除与插入是一件事：中间崩掉会留下「旧回答已删、新回答没写」的空洞，
     * 而这条路径是用户点一次按钮就能走到的。
     *
     * [fromId] 为 0 时只插入不删除 —— 调用方用它统一两条写入路径
     * （普通发送没有要替换的旧消息）。
     */
    @Transaction
    suspend fun replaceMessagesFrom(
        sessionId: String,
        fromId: Long,
        message: ChatMessageEntity,
    ) {
        if (fromId > 0L) deleteMessagesFrom(sessionId, fromId)
        insertMessage(message)
    }

    /**
     * 某个会话里所有附图文件名。
     *
     * 删会话前先取走：行删掉之后就查不出这个会话有哪些图了，
     * 对应的文件会永远留在应用目录里。
     */
    @Query("SELECT imagePath FROM chat_messages WHERE sessionId = :sessionId AND imagePath IS NOT NULL")
    suspend fun imagePathsOf(sessionId: String): List<String>

    /** 清空全部聊天记录 */
    @Query("DELETE FROM chat_messages")
    suspend fun clearMessages()

    @Query("DELETE FROM chat_sessions")
    suspend fun clearSessions()

    /**
     * 一键清除：消息与会话必须一起清。
     *
     * 分两步执行时，中间那一刻的库是「会话还在、消息全没了」——
     * 这期间任何一次界面回读都会看到一个空会话，而它本该整体消失。
     */
    @Transaction
    suspend fun clearAllChat() {
        clearMessages()
        clearSessions()
    }
}
