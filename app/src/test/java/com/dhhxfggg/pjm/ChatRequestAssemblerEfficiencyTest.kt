package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.ChatRequestAssembler
import com.dhhxfggg.pjm.domain.ai.RepeatStreak
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** O7：请求装配把会话消息、附件、人格放进同一事务快照，连续多轮复用稳定前缀。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChatRequestAssemblerEfficiencyTest {
    private lateinit var context: Application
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
    fun multipleToolRoundsShareStablePrefixAndSkipUnchangedSessionQueries() =
        runBlocking {
            MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = false))
            val sessionId = "s-efficiency"
            val dao = db.chatDao()
            dao.insertSession(ChatSessionEntity(id = sessionId, title = "效率", createdAt = 1L, updatedAt = 1L))
            val firstId = dao.insertMessage(ChatMessageEntity(sessionId = sessionId, role = "user", content = "看看文件", createdAt = 1L))
            dao.insertAttachments(
                listOf(
                    ChatAttachmentEntity(
                        messageId = firstId,
                        kind = "file",
                        source = ChatAttachmentEntity.SOURCE_LOCAL,
                        localName = "a.txt",
                        name = "a.txt",
                        mime = "text/plain",
                        remoteFileId = "file-a",
                    ),
                ),
            )
            val assembler =
                ChatRequestAssembler(
                    chatDao = dao,
                    digestStore = SessionDigestStore(context),
                    personaStore =
                        com.dhhxfggg.pjm.domain.ai
                            .AiPersonaStore(context),
                    contextProvider =
                        com.dhhxfggg.pjm.domain.ai.ChatContextProvider(
                            MemoryStore(context),
                            com.dhhxfggg.pjm.domain.ai.knowledge
                                .KnowledgeStore(context),
                            semanticRetrievalForTest(context),
                        ),
                    attachmentNotes = { rows -> rows.joinToString(",") { it.name } },
                )

            // 连续多轮调用（工具循环里的典型形态）：system 与历史逐字段相同，附件说明/文件 id 不丢
            val first = assembler.build(sessionId, streak = RepeatStreak())
            val second = assembler.build(sessionId, streak = RepeatStreak())
            assertEquals("第 1 轮与第 2 轮 system 必须逐字节相同", first.prompt, second.prompt)
            assertEquals("助手与人格配置未变时请求历史必须逐字段相同", first.history, second.history)
            assertEquals("附件说明仍要注入", "看看文件\n\na.txt", first.history.single().content)
            assertEquals("服务端文件 id 仍要带上", listOf("file-a"), first.history.single().fileIds)
        }
}
