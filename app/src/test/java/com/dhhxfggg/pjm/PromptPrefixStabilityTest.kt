package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiFileUploader
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.CabinetFileLocator
import com.dhhxfggg.pjm.domain.ai.ChatAttachmentStore
import com.dhhxfggg.pjm.domain.ai.ChatContextBudgetStore
import com.dhhxfggg.pjm.domain.ai.ChatContextProvider
import com.dhhxfggg.pjm.domain.ai.ChatImageStore
import com.dhhxfggg.pjm.domain.ai.ChatRequestAssembler
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.RepeatStreak
import com.dhhxfggg.pjm.domain.ai.ToolImage
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import com.dhhxfggg.pjm.domain.ai.search.SearchAccessResolver
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 提示词前缀缓存友好性：动态内容只能出现在请求末尾，绝不能改写 system 或夹进历史中间。
 *
 * 服务商的前缀缓存按「请求开头连续相同的 token」命中。system 里掺入随轮次变化的内容、
 * 或把语气/记忆块插到上一轮回答与下一轮提问之间，都会让下一轮请求从第一个消息起就失配。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PromptPrefixStabilityTest {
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

    private class RecordingProvider : AiProvider {
        override val id: String = "recording"

        val requests = mutableListOf<AiRequest>()

        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult = generateStreaming(request, {}, toolsJson)

        override suspend fun generateStreaming(
            request: AiRequest,
            onDelta: (String) -> Unit,
            toolsJson: String?,
        ): AiResult {
            requests.add(request)
            onDelta("回答")
            return AiResult.Success("回答", id)
        }
    }

    private fun service(provider: AiProvider): ChatService {
        val registry = AiProviderRegistry()
        registry.register(provider)
        return ChatService(
            chatDao = db.chatDao(),
            providerRegistry = registry,
            toolRegistry = registryWith(),
            policyStore = AgentPolicyStore(context),
            personaStore = AiPersonaStore(context),
            searchAccess =
                SearchAccessResolver(
                    context = context,
                    settingsStore = SearchSettingsStore(context),
                    providerStore = AiProviderStore(context),
                ),
            imageStore = ChatImageStore(context),
            attachmentStore = ChatAttachmentStore(context),
            cabinetFiles =
                object : CabinetFileLocator {
                    override suspend fun locate(relativePath: String) = null
                },
            providerStore = AiProviderStore(context),
            fileUploader = AiFileUploader(context),
            memoryStore = MemoryStore(context),
            knowledgeStore = KnowledgeStore(context),
            semanticRetrieval = semanticRetrievalForTest(context),
            toolPreferences = ToolPreferencesStore(context),
            digestStore = SessionDigestStore(context),
            contextBudgetStore = ChatContextBudgetStore(context),
        )
    }

    private fun assembler(): ChatRequestAssembler =
        ChatRequestAssembler(
            chatDao = db.chatDao(),
            digestStore = SessionDigestStore(context),
            personaStore = AiPersonaStore(context),
            contextProvider = ChatContextProvider(MemoryStore(context), KnowledgeStore(context), semanticRetrievalForTest(context)),
            attachmentNotes = { null },
        )

    private fun isDynamicBlock(content: String): Boolean = content.contains("【相关记忆】") || content.contains("【推断的语气】") || content.contains("同样的参数")

    @Test
    fun consecutiveTurnsKeepSystemPromptAndStoredHistoryByteIdentical() =
        runBlocking {
            val provider = RecordingProvider()
            val chat = service(provider)
            val session = chat.createSession("第一问")
            MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = true))
            MemoryStore(context).addEntry("用户喜欢喝拿铁", importance = 4)
            val mood = MoodState(label = "疲惫", tone = "安慰", confidence = 0.8, createdAt = System.currentTimeMillis())
            chat.send(session.id, "第一问", mood = mood)
            chat.send(session.id, "第二问", mood = mood)
            chat.send(session.id, "第三问", mood = mood)

            val requests = provider.requests
            assertEquals("三轮对话应各发一次请求", 3, requests.size)
            // 1) system 提示词逐字节一致：重复调用提醒等动态内容不得再拼进这里
            assertEquals("第 2 轮 system 必须与第 1 轮逐字节一致", requests[0].prompt, requests[1].prompt)
            assertEquals("第 3 轮 system 必须与第 2 轮逐字节一致", requests[1].prompt, requests[2].prompt)
            // 2) 动态上下文只出现在本轮（最后一条）用户消息的尾部；前面任何历史消息都不许混入
            val questions = listOf("第一问", "第二问", "第三问")
            for ((index, request) in requests.withIndex()) {
                val history = request.history
                val earlier = history.dropLast(1)
                assertTrue("第 ${index + 1} 轮更早的历史里不能有任何动态块: $earlier", earlier.none { isDynamicBlock(it.content) })
                val currentTurn = history.last()
                assertEquals("本轮用户消息的角色必须是 user", "user", currentTurn.role)
                assertTrue("本轮用户消息必须以用户原话开头", currentTurn.content.startsWith(questions[index]))
                assertTrue("动态块必须带记忆块", currentTurn.content.contains("【相关记忆】"))
                assertTrue(
                    "动态块必须带语气块",
                    currentTurn.content.contains("【推断的语气】") && currentTurn.content.contains("疲惫"),
                )
                // 动态内容全部位于提问原文之后（即整个请求的最末端）
                val bodyEnd = currentTurn.content.indexOf("\n\n")
                assertTrue("提问与动态块之间必须有分隔", bodyEnd > questions[index].length - 1)
                assertTrue("用户原话之后才允许出现动态内容", isDynamicBlock(currentTurn.content.substring(bodyEnd)))
            }
            // 3) 稳定前缀：上一轮请求里，除「末尾那条被追加了动态内容的提问」之外的全部消息，
            //    必须与下一轮请求的同位置历史逐字段相等；末尾提问的正文（用户原话部分）也逐字相同。
            //    （上一轮的动态块只存在于请求末尾，下一轮重放历史时不会带上它——这正是缓存能命中的原因。）
            for (index in 1 until requests.size) {
                val previous = requests[index - 1].history
                val stableOlder = previous.dropLast(1)
                val current = requests[index].history
                assertEquals(
                    "第 ${index + 1} 轮请求必须以第 $index 轮的 system+更早历史为稳定前缀",
                    stableOlder,
                    current.take(stableOlder.size),
                )
                // 上一轮末尾那条提问：用户原话（动态块之前的部分）必须与下一轮重放出来的同一条消息逐字相同
                val previousQuestionText = previous.last().content.substringBefore("\n\n")
                val replayedQuestion = current[stableOlder.size]
                assertEquals("重放的提问角色", "user", replayedQuestion.role)
                assertEquals("第 ${index + 1} 轮重放的上一轮提问必须与上一轮发出的原话逐字相同", previousQuestionText, replayedQuestion.content)
                assertEquals("提问之后紧跟上一轮的助手回答", "回答", current[stableOlder.size + 1].content)
                assertEquals("再之后才是本轮提问", questions[index], current[stableOlder.size + 2].content.substringBefore("\n\n"))
            }
            // 4) 动态块不落库、不污染历史：已落库的问答保持原样，库里没有注入内容
            //    第 1 轮只有本轮提问（它本身就是末尾那条）；第 2 轮更早的历史是 [第一问, 回答]；
            //    第 3 轮是 [第一问, 回答, 第二问, 回答] —— 全部是真实问答，没有任何注入块。
            assertEquals(emptyList<String>(), requests[0].history.dropLast(1).map { it.content })
            assertEquals(listOf("第一问", "回答"), requests[1].history.dropLast(1).map { it.content })
            assertEquals(
                listOf("第一问", "回答", "第二问", "回答"),
                requests[2].history.dropLast(1).map { it.content },
            )
            val stored = chat.messages(session.id).map { it.content }
            assertEquals(listOf("第一问", "回答", "第二问", "回答", "第三问", "回答"), stored)
            assertTrue("落库的历史里不应出现注入的记忆或语气", stored.none { isDynamicBlock(it) })
        }

    @Test
    fun repeatedToolWarningIsMovedOutOfSystemPromptIntoTrailingContext() =
        runBlocking {
            MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = false))
            val sessionId = "s-streak"
            db.chatDao().insertSession(ChatSessionEntity(id = sessionId, title = "重复工具", createdAt = 1L, updatedAt = 1L))
            db.chatDao().insertMessage(ChatMessageEntity(sessionId = sessionId, role = "user", content = "查一下", createdAt = 1L))
            val assembler = assembler()
            val plain = assembler.build(sessionId)

            val streak = RepeatStreak()
            val call = AiToolCall(id = "c1", name = "list_cabinet", arguments = "{}")
            repeat(RepeatStreak.WARN_THRESHOLD) { streak.observe(call) }
            assertTrue("测试前提：连续重复达到阈值后应提醒", streak.shouldWarn())
            val warned = assembler.build(sessionId, streak = streak)

            assertEquals("system 提示词不能随重复次数变化，否则前缀缓存每轮失效", plain.prompt, warned.prompt)
            assertFalse("重复调用提醒不能再拼进 system", warned.prompt.contains(streak.warningText()))
            assertFalse("system 里不应出现提醒措辞", warned.prompt.contains("同样的参数"))
            assertEquals("不应多出一条独立的注入消息", 1, warned.history.size)
            val tail = warned.history.last()
            assertEquals("本轮提问仍是同一条 user 消息", "user", tail.role)
            assertTrue("用户原话仍在最前面", tail.content.startsWith("查一下\n\n"))
            assertTrue("重复调用提醒必须移到末尾临时上下文", tail.content.endsWith(streak.warningText()))
            assertEquals("没有动态块时历史原样不动", listOf("查一下"), plain.history.map { it.content })
            assertTrue("没有触发提醒时不应凭空多出临时上下文", plain.history.none { it.content.contains("同样的参数") })
        }

    @Test
    fun visionInputTextCarriesSameTrailingSuffixAsHistoryDuplicate() =
        runBlocking {
            MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = false))
            val sessionId = "s-vision"
            db.chatDao().insertSession(ChatSessionEntity(id = sessionId, title = "带图提问", createdAt = 1L, updatedAt = 1L))
            db.chatDao().insertMessage(ChatMessageEntity(sessionId = sessionId, role = "user", content = "看看这张图", createdAt = 1L))
            val streak = RepeatStreak()
            val call = AiToolCall(id = "c1", name = "list_cabinet", arguments = "{}")
            repeat(RepeatStreak.WARN_THRESHOLD) { streak.observe(call) }
            val request =
                assembler().build(
                    sessionId = sessionId,
                    streak = streak,
                    currentText = "看看这张图",
                    inputImages = listOf(ToolImage(byteArrayOf(1, 2, 3), "image/png")),
                )

            assertEquals("有图时本轮提问走 inputText", "看看这张图", request.inputText?.substringBefore("\n\n"))
            assertEquals("本轮历史里的副本与 inputText 必须逐字相同，协议层才能去重", request.inputText, request.history.last().content)
            assertTrue("两者尾部都要带重复提醒", request.inputText!!.endsWith(streak.warningText()))
            assertFalse("system 提示词不能含动态提醒", request.prompt.contains(streak.warningText()))
        }
}
