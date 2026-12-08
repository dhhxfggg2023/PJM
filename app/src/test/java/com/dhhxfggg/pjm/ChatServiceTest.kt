package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 聊天编排（落库、重新生成、工具回喂）的契约测试。
 *
 * ### 为什么这组断言必须有
 *
 * 「重新生成」这里有个很容易写错的点：**提问不能被插两次**。
 * 之前的一版实现里，`regenerate` 删掉旧答案后复用了 `send`，
 * 而 `send` 会再插一条用户消息 —— 同一个问题在对话里出现了两次。
 * 后果不只是界面难看：**下一次请求的上下文里会同时带上两个问题**，
 * 模型会以为自己被问了两遍，回答变得莫名其妙。
 *
 * 这种 bug 靠肉眼看截图很难发现（要恰好点一次「重新生成」并往下翻），
 * 所以必须用测试钉住。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatServiceTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase

    /** 假提供方：每次返回一句可预测的答案 */
    private class FakeProvider(
        override val id: String = "fake",
        private val answers: MutableList<String> = mutableListOf("答案"),
    ) : AiProvider {
        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult {
            val text = if (answers.size > 1) answers.removeAt(0) else answers.first()
            return AiResult.Success(text, id)
        }

        override suspend fun generateStreaming(
            request: AiRequest,
            onDelta: (String) -> Unit,
            toolsJson: String?,
        ): AiResult {
            val text = if (answers.size > 1) answers.removeAt(0) else answers.first()
            onDelta(text)
            return AiResult.Success(text, id)
        }
    }

    /** 假工具：不需要真实实现，只是让注册表非空 */
    private class FakeTool(
        override val name: String = "list_cabinet",
    ) : AiTool {
        override val description: String = "列出文件"
        override val actionClass: AiActionClass = AiActionClass.READ_META
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope = ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
    }

    /** 提议调工具的提供方：第一轮提议工具，第二轮给答案 */
    private class ToolProposingProvider : AiProvider {
        private var round = 0

        override val id: String = "tool-proposer"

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
            round++
            return if (round == 1) {
                AiResult.Success(
                    text = "",
                    providerId = id,
                    toolCalls = listOf(AiToolCall(id = "call-1", name = "list_cabinet", arguments = "{}")),
                )
            } else {
                onDelta("查完了")
                AiResult.Success("查完了", id)
            }
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** 组一个 ChatService：真 DAO + 假提供方 + 假工具 */
    private fun service(
        provider: AiProvider = FakeProvider(),
        policyStore: AgentPolicyStore = AgentPolicyStore(context),
    ): Pair<ChatService, AiProviderRegistry> {
        val registry = AiProviderRegistry()
        registry.register(provider)
        val chatService =
            ChatService(
                chatDao = db.chatDao(),
                providerRegistry = registry,
                toolRegistry = AiToolRegistry(listOf(FakeTool())),
                policyStore = policyStore,
                personaStore = AiPersonaStore(context),
                searchStore = SearchSettingsStore(context),
            )
        return chatService to registry
    }

    @Test
    fun send_storesUserMessageAndAnswer() =
        runBlocking {
            val (service, _) = service()
            val session = service.createSession("你好")
            val result = service.send(session.id, "你好")

            assertTrue(result is ChatService.ChatResult.Success)
            val messages = service.messages(session.id)
            assertEquals(2, messages.size)
            assertEquals("user", messages[0].role)
            assertEquals("assistant", messages[1].role)
        }

    @Test
    fun regenerate_doesNotDuplicateTheUserQuestion() =
        runBlocking {
            val provider = FakeProvider(answers = mutableListOf("第一个答案", "第二个答案"))
            val (service, _) = service(provider)
            val session = service.createSession("你好")
            service.send(session.id, "你好")

            val assistantId = service.messages(session.id).last().id
            service.regenerate(session.id, assistantId)

            val messages = service.messages(session.id)
            // 必须是：问 + 答（两条），不是：问 + 问 + 答
            assertEquals("重新生成不能重复插入提问", 2, messages.size)
            assertEquals("user", messages[0].role)
            assertEquals("assistant", messages[1].role)
            assertEquals("你好", messages[0].content)
            assertEquals("第二个答案", messages[1].content)
        }

    @Test
    fun regenerate_replacesTheOldAnswer() =
        runBlocking {
            val provider = FakeProvider(answers = mutableListOf("旧答案", "新答案"))
            val (service, _) = service(provider)
            val session = service.createSession("你好")
            service.send(session.id, "你好")
            assertEquals("旧答案", service.messages(session.id).last().content)

            val assistantId = service.messages(session.id).last().id
            service.regenerate(session.id, assistantId)

            val messages = service.messages(session.id)
            assertEquals(2, messages.size)
            assertEquals("新答案", messages.last().content)
        }

    @Test
    fun regenerate_ofUnknownMessage_fails() =
        runBlocking {
            val (service, _) = service()
            val session = service.createSession("你好")
            service.send(session.id, "你好")
            val result = service.regenerate(session.id, 999999L)
            assertTrue(result is ChatService.ChatResult.Failed)
        }

    @Test
    fun toolResult_isStoredWithToolRole() =
        runBlocking {
            // 提供方提议调工具 → 工具结果必须以 role=tool 落库
            val provider = ToolProposingProvider()
            val (service, _) = service(provider)
            val session = service.createSession("查一下")
            service.send(session.id, "查一下")

            val messages = service.messages(session.id)
            assertTrue(messages.any { it.role == "tool" })
            val toolMessage = messages.first { it.role == "tool" }
            assertEquals("list_cabinet", toolMessage.toolName)
            // 原生 tool 消息必须带 toolCallId，否则回喂时部分服务端直接 400
            assertTrue("工具结果必须带调用标识", !toolMessage.toolCallId.isNullOrBlank())
        }
}
