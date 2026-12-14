package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 删会话必须真的删掉消息与附件。
 *
 * 建表 SQL 写了 ON DELETE CASCADE，但 SQLite 默认不启用外键；
 * Room 的生成代码会在 onOpen 里执行 PRAGMA foreign_keys = ON，
 * 这条测试钉住「运行时确实打开了」，而不是只在 schema 里写了约束。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatCascadeTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun deletingSessionCascadesMessagesAndAttachments() =
        runBlocking {
            val dao = db.chatDao()
            dao.insertSession(ChatSessionEntity(id = "s1", title = "会话", createdAt = 1, updatedAt = 1))
            val messageId =
                dao.insertMessage(
                    ChatMessageEntity(
                        sessionId = "s1",
                        role = "user",
                        content = "正文",
                        createdAt = 2,
                    ),
                )
            dao.insertAttachments(
                listOf(
                    ChatAttachmentEntity(
                        messageId = messageId,
                        kind = ChatAttachmentEntity.KIND_FILE,
                        source = ChatAttachmentEntity.SOURCE_LOCAL,
                        name = "a.txt",
                    ),
                ),
            )

            dao.deleteSession("s1")

            assertEquals("消息必须随会话级联删除", 0, dao.messages("s1").size)
            assertEquals("附件必须随消息级联删除", 0, dao.attachmentsOfSession("s1").size)
        }
}
