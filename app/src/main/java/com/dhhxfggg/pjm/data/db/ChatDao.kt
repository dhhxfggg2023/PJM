package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity

/** 一次请求装配所需的完整会话快照：消息、附件、会话配置在同一事务里读出。 */
data class ChatRequestSnapshot(
    val session: ChatSessionEntity?,
    val messages: List<ChatMessageEntity>,
    val attachments: List<ChatAttachmentEntity>,
)

/**
 * 聊天记录的数据访问。
 *
 * 会话列表按 updatedAt 倒序 —— 最近聊的排前面。
 */
@Dao
interface ChatDao {
    /** 会话列表（不含已归档） */
    @Query("SELECT * FROM chat_sessions WHERE archived = 0 ORDER BY pinned DESC, updatedAt DESC")
    suspend fun sessions(): List<ChatSessionEntity>

    /** 全部会话（含已归档） */
    @Query("SELECT * FROM chat_sessions ORDER BY pinned DESC, updatedAt DESC")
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

    /** 置顶 / 取消置顶 */
    @Query("UPDATE chat_sessions SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(
        id: String,
        pinned: Boolean,
    )

    /** 分组 / 取消分组 */
    @Query("UPDATE chat_sessions SET groupName = :groupName WHERE id = :id")
    suspend fun setGroupName(
        id: String,
        groupName: String?,
    )

    /** 按标题或消息正文搜索会话（去重，置顶优先） */
    @Query(
        "SELECT DISTINCT s.* FROM chat_sessions s LEFT JOIN chat_messages m ON m.sessionId = s.id " +
            "WHERE s.title LIKE '%' || :query || '%' OR m.content LIKE '%' || :query || '%' " +
            "ORDER BY s.pinned DESC, s.updatedAt DESC",
    )
    suspend fun searchSessions(query: String): List<ChatSessionEntity>

    /** 按分组筛选会话 */
    @Query("SELECT * FROM chat_sessions WHERE groupName = :groupName ORDER BY pinned DESC, updatedAt DESC")
    suspend fun sessionsByGroup(groupName: String): List<ChatSessionEntity>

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

    /**
     * 一次请求装配所需的全部会话数据，**在同一事务里一次读出**（O7）。
     *
     * 以前装配器分三次独立查询：最近消息、全会话附件、会话人格。
     * 工具循环连调多轮时每轮都重发这三趟查询，而且三趟之间若有新消息写入，
     * 还会拼出「消息是旧快照、附件是新快照」的不一致请求。
     * 收进一个只读事务后，一次 Binder 往返换来互相一致的快照。
     */
    @Transaction
    suspend fun requestSnapshot(
        sessionId: String,
        limit: Int,
    ): ChatRequestSnapshot =
        ChatRequestSnapshot(
            session = session(sessionId),
            messages = latestMessages(sessionId, limit),
            attachments = attachmentsOfSession(sessionId),
        )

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
     * 与 [replaceMessagesFrom] 相同，但同时写入这条回答带的附件
     * （AI 用 `send_file_to_user` 发给用户的文件）。
     *
     * ### 为什么要单独一个事务
     * 回答正文与它附带的文件必须同时成立：只写正文，用户会看到
     * 「文件已发给你」却没有附件；只写附件，则是一条没有出处的孤儿行。
     */
    @Transaction
    suspend fun replaceMessagesFromWithAttachments(
        sessionId: String,
        fromId: Long,
        message: ChatMessageEntity,
        attachments: List<ChatAttachmentEntity>,
    ): Long {
        if (fromId > 0L) deleteMessagesFrom(sessionId, fromId)
        val id = insertMessage(message)
        if (attachments.isNotEmpty()) {
            insertAttachments(attachments.map { it.copy(messageId = id) })
        }
        return id
    }

    /**
     * 某个会话里所有附图文件名。
     *
     * 删会话前先取走：行删掉之后就查不出这个会话有哪些图了，
     * 对应的文件会永远留在应用目录里。
     */
    @Query("SELECT imagePath FROM chat_messages WHERE sessionId = :sessionId AND imagePath IS NOT NULL")
    suspend fun imagePathsOf(sessionId: String): List<String>

    // ---- 附件 ----

    @Insert
    suspend fun insertAttachments(rows: List<ChatAttachmentEntity>)

    /**
     * 插入一条用户消息和它的附件，**一个事务**。
     *
     * ### 为什么必须原子
     * 分两次写的话，中间崩掉会留下「有提问、没附件」的行：
     * 用户明明发了一张图，界面上却只有一句「这是什么」，而附件永远补不回来。
     *
     * 附件行的 messageId 只能在这里填 —— 消息 id 由插入产生，
     * 调用方拿不到（先插消息再查 id 会多一次查询，而且中间可能插入别人的消息）。
     */
    @Transaction
    suspend fun insertUserMessage(
        message: ChatMessageEntity,
        attachments: List<ChatAttachmentEntity>,
    ): Long {
        val id = insertMessage(message)
        if (attachments.isNotEmpty()) {
            insertAttachments(attachments.map { it.copy(messageId = id) })
        }
        return id
    }

    /**
     * 一个会话的全部附件，**一条查询**。
     *
     * ### 为什么不是「每条消息查一次」
     * 界面回读一个会话时先拿消息列表、再逐条查附件，就是典型的 N+1：
     * 一屏 50 条消息要 51 次查询，而其中 49 次是空的。
     * 这里用 join 一次取全会话的附件，调用方按 messageId 分组即可。
     *
     * 走 `chat_messages(sessionId)` 索引 + `chat_attachments(messageId)` 索引，
     * 与「库里有几万个文件」无关 —— 附件只和消息数量有关。
     */
    @Query(
        "SELECT a.* FROM chat_attachments a " +
            "INNER JOIN chat_messages m ON a.messageId = m.id " +
            "WHERE m.sessionId = :sessionId ORDER BY a.id ASC",
    )
    suspend fun attachmentsOfSession(sessionId: String): List<ChatAttachmentEntity>

    /** 单条消息的附件（新消息落库后立刻回读用） */
    @Query("SELECT * FROM chat_attachments WHERE messageId = :messageId ORDER BY id ASC")
    suspend fun attachmentsOfMessage(messageId: Long): List<ChatAttachmentEntity>

    /** 记下某个附件上传后的服务端文件 id（下一轮请求要重新引用它） */
    @Query("UPDATE chat_attachments SET remoteFileId = :fileId WHERE id = :attachmentId")
    suspend fun setRemoteFileId(
        attachmentId: Long,
        fileId: String,
    )

    /**
     * 会话里全部本地附件的文件名。
     *
     * 删会话前先取走：行被 CASCADE 删掉之后就查不出这个会话有哪些本地文件了，
     * 它们会永远留在应用私有目录里。
     */
    @Query(
        "SELECT a.localName FROM chat_attachments a " +
            "INNER JOIN chat_messages m ON a.messageId = m.id " +
            "WHERE m.sessionId = :sessionId AND a.localName IS NOT NULL",
    )
    suspend fun localNamesOf(sessionId: String): List<String>

    /** 全部本地附件的文件名（一键清除聊天记录时用） */
    @Query("SELECT localName FROM chat_attachments WHERE localName IS NOT NULL")
    suspend fun allLocalNames(): List<String>

    /** 某条消息起（含）之后全部本地附件文件名（重新生成替换旧回答后清理磁盘用） */
    @Query(
        "SELECT a.localName FROM chat_attachments a " +
            "INNER JOIN chat_messages m ON a.messageId = m.id " +
            "WHERE m.sessionId = :sessionId AND m.id >= :fromId AND a.localName IS NOT NULL",
    )
    suspend fun localNamesFrom(
        sessionId: String,
        fromId: Long,
    ): List<String>

    /** 某条消息起（含）之后的旧版 chat_messages.imagePath 文件名 */
    @Query("SELECT imagePath FROM chat_messages WHERE sessionId = :sessionId AND id >= :fromId AND imagePath IS NOT NULL")
    suspend fun imagePathsFrom(
        sessionId: String,
        fromId: Long,
    ): List<String>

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
