package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiEndReason
import com.dhhxfggg.pjm.domain.ai.AiFileUploader
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.CabinetFileLocator
import com.dhhxfggg.pjm.domain.ai.ChatAttachment
import com.dhhxfggg.pjm.domain.ai.ChatAttachmentStore
import com.dhhxfggg.pjm.domain.ai.ChatContextBudgetStore
import com.dhhxfggg.pjm.domain.ai.ChatImageStore
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.OutgoingAttachment
import com.dhhxfggg.pjm.domain.ai.TRUNCATED_STREAM_MARK
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolImage
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigest
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import com.dhhxfggg.pjm.domain.ai.search.SearchAccessResolver
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

    /** 记录最后一次请求的提供方：用来断言「发出去的到底是什么」 */
    private class CapturingProvider : AiProvider {
        override val id: String = "capturing"

        @Volatile
        var last: AiRequest? = null

        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult {
            last = request
            return AiResult.Success("答案", id)
        }

        override suspend fun generateStreaming(
            request: AiRequest,
            onDelta: (String) -> Unit,
            toolsJson: String?,
        ): AiResult {
            last = request
            onDelta("答案")
            return AiResult.Success("答案", id)
        }
    }

    /** 永远挂起的提供方：模拟「回答还没到，用户按了停止」 */
    private class SuspendingProvider : AiProvider {
        override val id: String = "suspending"

        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult = suspendCancellableCoroutine { }

        override suspend fun generateStreaming(
            request: AiRequest,
            onDelta: (String) -> Unit,
            toolsJson: String?,
        ): AiResult = suspendCancellableCoroutine { }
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
    private class ToolProposingProvider(
        private val toolName: String = "list_cabinet",
    ) : AiProvider {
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
                    toolCalls = listOf(AiToolCall(id = "call-1", name = toolName, arguments = "{}")),
                )
            } else {
                onDelta("查完了")
                AiResult.Success("查完了", id)
            }
        }
    }

    /**
     * 慢工具：卡在「执行」里不出来。
     *
     * 用来验证两件事：超时会被如实报给模型、用户取消不会被当成工具失败。
     */
    private class SlowTool(
        override val name: String = "slow_tool",
        override val timeoutMs: Long = 50L,
        private val started: CompletableDeferred<Unit>? = null,
    ) : AiTool {
        override val description: String = "很慢的工具"
        override val actionClass: AiActionClass = AiActionClass.READ_META
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            started?.complete(Unit)
            delay(10_000)
            return ToolEnvelope.Ok(toolName = name, payload = textPayload("太晚了"))
        }
    }

    /** 记录自己在哪个线程上执行：用来证明工具不在主线程跑 */
    private class ThreadRecordingTool(
        override val name: String = "thread_tool",
    ) : AiTool {
        @Volatile
        var ranOnMain: Boolean? = null

        override val description: String = "记录执行线程"
        override val actionClass: AiActionClass = AiActionClass.READ_META
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            ranOnMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
            return ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
        }
    }

    /** 记录每次收到的请求内容，用来断言「上下文里有什么」 */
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

    /** 先提议一次工具、再给答案的提供方，并记录请求 */
    private class ToolThenAnswerRecordingProvider : AiProvider {
        override val id: String = "tool-then-answer"

        val requests = mutableListOf<AiRequest>()
        private var round = 0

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

    /** 永远失败的提供方：用来验证「请求失败不能丢旧数据」 */
    private class FailingProvider : AiProvider {
        override val id: String = "failing"

        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult = AiResult.Failed(UiText.DynamicString("网络中断"))

        override suspend fun generateStreaming(
            request: AiRequest,
            onDelta: (String) -> Unit,
            toolsJson: String?,
        ): AiResult = AiResult.Failed(UiText.DynamicString("网络中断"))
    }

    /** 连续提议 4 轮工具，最后收尾时流中断：截断不能因为 MAX_STEPS 被当成完整回答 */
    private class ToolLoopThenTruncatedProvider : AiProvider {
        private var round = 0

        override val id: String = "tool-loop-truncated"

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
            return if (round <= ChatService.MAX_TOOL_ROUNDS) {
                AiResult.Success(
                    text = "",
                    providerId = id,
                    toolCalls = listOf(AiToolCall(id = "call-$round", name = "list_cabinet", arguments = "{\"round\":$round}")),
                )
            } else {
                onDelta("最终回答")
                AiResult.Success("最终回答", id, truncated = true)
            }
        }
    }

    /** 连续 4 轮取图，最后收尾：最后一次请求必须仍带着工具刚取回的图 */
    private class ImageToolLoopProvider(
        private val answerAfterTools: String = "看到了",
    ) : AiProvider {
        override val id: String = "image-tool-loop"
        val requests = mutableListOf<AiRequest>()
        private var round = 0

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
            round++
            return if (round <= ChatService.MAX_TOOL_ROUNDS) {
                AiResult.Success(
                    text = "",
                    providerId = id,
                    toolCalls =
                        listOf(
                            AiToolCall(
                                id = "image-$round",
                                name = "view_cabinet_image",
                                arguments = "{\"round\":$round}",
                            ),
                        ),
                )
            } else {
                onDelta(answerAfterTools)
                AiResult.Success(answerAfterTools, id)
            }
        }
    }

    private class ImageTool : AiTool {
        override val name: String = "view_cabinet_image"
        override val description: String = "看图"
        override val actionClass: AiActionClass = AiActionClass.READ_CONTENT
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
            ToolEnvelope.Ok(
                toolName = name,
                payload = textPayload("图片"),
                images = listOf(ToolImage(byteArrayOf(1, 2, 3), "image/png")),
            )
    }

    /** AI 生成文件发给用户：回执带 sent_name + sent_content，ChatService 会落一份本地附件 */
    private class SendFileTool : AiTool {
        override val name: String = "send_file_to_user"
        override val description: String = "把生成的文件发给用户"
        override val actionClass: AiActionClass = AiActionClass.READ_META
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
            ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("sent_name", JsonPrimitive("notes.txt"))
                        put("sent_content", JsonPrimitive("第一版内容"))
                    },
            )
    }

    /** 第一轮调 send_file_to_user，之后每次直接给答案（重新生成走第三次） */
    private class SendFileThenAnswerProvider : AiProvider {
        override val id: String = "send-file-then-answer"
        private var calls = 0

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
            calls++
            return if (calls == 1) {
                AiResult.Success(
                    text = "",
                    providerId = id,
                    toolCalls = listOf(AiToolCall(id = "send-1", name = "send_file_to_user", arguments = "{}")),
                )
            } else {
                onDelta("回答$calls")
                AiResult.Success("回答$calls", id)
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

    /**
     * 组一个 ChatService：真 DAO + 假提供方 + 假工具。
     *
     * @param policyStore 授权策略。默认是「全部静默放行」——
     *   默认策略下写/删/联网类操作会**挂起等用户批准**，
     *   而这些测试不测审批流程，会一直等下去。
     */
    private fun service(
        provider: AiProvider = FakeProvider(),
        policyStore: AgentPolicyStore = silentPolicyStore(),
        tools: List<AiTool> = listOf(FakeTool()),
    ): Pair<ChatService, AiProviderRegistry> {
        val registry = AiProviderRegistry()
        registry.register(provider)
        val chatService =
            ChatService(
                chatDao = db.chatDao(),
                providerRegistry = registry,
                toolRegistry = registryWith(*tools.toTypedArray()),
                policyStore = policyStore,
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
        return chatService to registry
    }

    /** 一份「全部静默放行」的策略：这些测试不测审批 */
    private fun silentPolicyStore(): AgentPolicyStore {
        val store = AgentPolicyStore(context)
        runBlocking {
            store.save(
                AgentPolicy(
                    // 默认全关（新用户的产品规则），测试要显式打开才能走到工具路径
                    read = AgentPolicy.Access.Allow,
                    modify = AgentPolicy.Access.Allow,
                    search = AgentPolicy.Access.Allow,
                    // 删除永远要问，这里给「拒绝」以免测试里挂起等审批
                    delete = AgentPolicy.Access.Deny,
                ),
            )
        }
        return store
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
    fun moodProviderRunsAfterUserMessageIsShown() =
        runBlocking {
            val (service, _) = service()
            val session = service.createSession("先显示再判断语气")
            var stored = false

            service.send(
                sessionId = session.id,
                text = "先显示再判断语气",
                moodProvider = {
                    assertTrue("心情判断必须排在用户消息落库之后，否则用户要等它才看到自己发的话", stored)
                    null
                },
                onUserMessageStored = { _, _ -> stored = true },
            )

            assertTrue(stored)
        }

    @Test
    fun finalAnswerRequestStillCarriesToolImages() =
        runBlocking {
            val provider = ImageToolLoopProvider()
            val (service, _) = service(provider = provider, tools = listOf(ImageTool()))
            val session = service.createSession("看图")

            service.send(session.id, "看图")

            val final = provider.requests.last()
            assertTrue(
                "MAX_STEPS 收尾请求必须仍带工具图片，否则模型看不到刚取回的图",
                final.history.any { message -> message.images.isNotEmpty() },
            )
        }

    /**
     * 模型连续调工具后最后一轮没给文字总结：不能报「服务返回了空内容」，
     * 要以本轮工具回执作为兜底回答，且不能让用户看到内部边界标记。
     */
    @Test
    fun emptyFinalAnswerFallsBackToToolReceipts() =
        runBlocking {
            val provider = ImageToolLoopProvider(answerAfterTools = "")
            val (service, _) = service(provider = provider, tools = listOf(ImageTool()))
            val session = service.createSession("看图")

            val result = service.send(session.id, "看图")

            assertTrue(result is ChatService.ChatResult.Success)
            val answer = service.messages(session.id).last { it.role == ChatService.ROLE_ASSISTANT }
            assertTrue(answer.content.isNotBlank())
            assertFalse(answer.content.contains(ToolEnvelope.BEGIN_MARKER))
            assertFalse(answer.content.contains(ToolEnvelope.END_MARKER))
        }

    /**
     * 有摘要时：被覆盖的历史整段消失，摘要作为**第一条**背景消息注入。
     *
     * 两件事必须同时成立。只丢历史不注入摘要，模型会突然不知道前面聊过什么；
     * 只注入不丢历史，等于每轮多花一笔重复的钱 —— 而这正是这个功能要解决的问题。
     */
    @Test
    fun digestReplacesCoveredHistoryAndIsInjectedFirst() =
        runBlocking {
            val provider = CapturingProvider()
            val (service, _) = service(provider = provider)
            val session = service.createSession("长会话")
            repeat(3) { index -> service.send(session.id, "问题" + index) }

            val rows = db.chatDao().latestMessages(session.id, 100).asReversed()
            // 覆盖到第二轮提问为止：之后的消息必须还在
            val covered = rows[2].id
            SessionDigestStore(context).save(
                sessionId = session.id,
                digest =
                    SessionDigest(
                        summary = "早期摘要内容",
                        coveredThroughId = covered,
                        coveredTurns = 1,
                        updatedAt = 1L,
                    ),
            )

            service.send(session.id, "新问题")

            val history = provider.last!!.history
            assertTrue(
                "摘要必须是第一条：它的开头是 " + history.first().content.take(40),
                history.first().content.startsWith(ChatService.DIGEST_HEADER),
            )
            assertTrue(history.first().content.contains("早期摘要内容"))
            assertTrue("被覆盖的提问不该再出现", history.none { it.content == "问题0" })
            assertTrue("被覆盖的提问不该再出现", history.none { it.content == "问题1" })
            assertTrue("本轮提问必须在", history.any { it.content == "新问题" })
        }

    /**
     * 工具不能在主线程上执行。
     *
     * `ask()` 跑在主线程协程里，而工具里有数据库查询、文件 IO 与媒体解码。
     * 不切线程时一次「查媒体信息」就能卡住整屏；这条用「工具自己报告所在线程」钉住。
     */
    @Test
    fun toolsRunOffTheMainThread() =
        runBlocking {
            val tool = ThreadRecordingTool()
            val (service, _) =
                service(
                    provider = ToolProposingProvider(toolName = tool.name),
                    tools = listOf(tool),
                )
            val session = service.createSession("跑个工具")
            service.send(session.id, "跑个工具")

            assertEquals("工具必须在后台线程执行，实际在主线程", false, tool.ranOnMain)
        }

    @Test
    fun discardFrom_removesInterruptedRoundButKeepsEarlierHistory() =
        runBlocking {
            val (service, _) = service()
            val session = service.createSession("会话")
            // 模拟：一轮完整问答 + 一轮被打断的提问和工具回执
            val first = db.chatDao().insertMessage(ChatMessageEntity(sessionId = session.id, role = "user", content = "第一轮问", createdAt = 1))
            db.chatDao().insertMessage(ChatMessageEntity(sessionId = session.id, role = "assistant", content = "第一轮答", createdAt = 2))
            val interruptedUser = db.chatDao().insertMessage(ChatMessageEntity(sessionId = session.id, role = "user", content = "被打断的问", createdAt = 3))
            db.chatDao().insertMessage(ChatMessageEntity(sessionId = session.id, role = "tool", content = "工具回执", createdAt = 4, toolName = "list_cabinet"))

            service.discardFrom(session.id, interruptedUser)

            val messages = service.messages(session.id)
            assertEquals("只保留被中断那轮之前的完整问答", 2, messages.size)
            assertEquals(first, messages[0].id)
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

    @Test
    fun latestMessages_returnsMostRecentInChronologicalOrder() =
        runBlocking {
            // 「最近 N 条」必须是最近的 N 条。正序 + LIMIT 拿到的是最早的那批，
            // 结果是模型看不到本轮提问，只会接着很久以前的话题聊。
            val dao = db.chatDao()
            val session = service().first.createSession("会话")
            repeat(5) { index ->
                dao.insertMessage(
                    ChatMessageEntity(
                        sessionId = session.id,
                        role = "user",
                        content = "第${index + 1}句",
                        createdAt = index.toLong(),
                    ),
                )
            }

            val latest = dao.latestMessages(session.id, 3)
            // DAO 本身按倒序返回（SQL 层就是 DESC），翻正序是调用方的事
            assertEquals(listOf("第5句", "第4句", "第3句"), latest.map { it.content })
            assertEquals(
                listOf("第3句", "第4句", "第5句"),
                latest.asReversed().map { it.content },
            )
        }

    @Test
    fun send_invokesUserMessageCallbackBeforeAsking() =
        runBlocking {
            // 提问落库后要立刻回调，界面才能马上显示这句话。
            // 回调晚于请求的话，用户要等整段回答生成完才看到自己问了什么。
            val (service, _) = service()
            val session = service.createSession("你好")
            var storedId = 0L
            service.send(
                sessionId = session.id,
                text = "你好",
                onUserMessageStored = { _, id -> storedId = id },
            )
            assertTrue("提问落库后必须回调", storedId > 0L)
            // 回调给的 id 必须就是那条提问 —— 界面拿它当取消时的回滚锚点，
            // 给错了会删到别的消息（或者一条都删不掉，留下没有回答的提问）。
            assertEquals(storedId, service.messages(session.id).first { it.role == "user" }.id)
        }

    @Test
    fun toolTimeout_isReportedToTheModelAndTheRoundStillFinishes() =
        runBlocking {
            // 工具卡住不能把整轮拖死。超时要如实告诉模型，让它换个做法接着答，
            // 而不是让它对着一个永远不返回的调用干等。
            val (service, _) = service(ToolProposingProvider(toolName = "slow_tool"), tools = listOf(SlowTool()))
            val session = service.createSession("会话")
            val result = service.send(session.id, "查一下")

            assertTrue("超时不能让整轮失败", result is ChatService.ChatResult.Success)
            val toolRows = service.messages(session.id).filter { it.role == "tool" }
            assertEquals("超时也要留下一条工具回执", 1, toolRows.size)
            assertTrue("模型必须知道自己撞了超时：${toolRows.first().content}", toolRows.first().content.contains("超过"))
        }

    @Test
    fun truncatedFinalAnswerAfterToolLimitIsStoredAsTruncated() =
        runBlocking {
            // 4 轮工具之后进入无工具收尾；这一路以前固定写 MAX_STEPS，
            // 没读 final.truncated，于是半截回答在历史里与完整回答一模一样。
            val (service, _) = service(ToolLoopThenTruncatedProvider())
            val session = service.createSession("查完再答")
            val result = service.send(session.id, "查完再答")

            assertTrue("有内容时仍应返回成功", result is ChatService.ChatResult.Success)
            assertEquals(
                "截断必须优先于 MAX_STEPS 报告",
                AiEndReason.TRUNCATED,
                (result as ChatService.ChatResult.Success).endReason,
            )
            val answer = service.messages(session.id).last { it.role == "assistant" }
            assertTrue(
                "落库正文必须带截断标记，实际：${answer.content}",
                answer.content.endsWith(TRUNCATED_STREAM_MARK),
            )
        }

    @Test
    fun cancellingWhileAToolRuns_isNotSwallowedAsAToolFailure() =
        runBlocking {
            // 用户按停止时工具正在跑：取消必须原样抛出去。
            // 以前这里被 runCatching 兜成一个「工具执行失败」的信封，循环接着往下走 ——
            // 界面上的停止看起来没生效，还会往历史里写一条假的失败记录。
            val started = CompletableDeferred<Unit>()
            val (service, _) =
                service(
                    ToolProposingProvider(toolName = "slow_tool"),
                    tools = listOf(SlowTool(timeoutMs = 60_000L, started = started)),
                )
            val session = service.createSession("会话")
            val job = launch { service.send(session.id, "查一下") }
            withTimeout(5_000) { started.await() }
            job.cancelAndJoin()

            assertTrue("取消不能被吞成正常结束", job.isCancelled)
            assertTrue("被取消的这一轮不该在历史里留下任何东西", service.messages(session.id).isEmpty())
        }

    @Test
    fun send_cancelledBeforeAnswer_leavesNoQuestionBehind() =
        runBlocking {
            // 「停止」的语义是「这一轮当没发生过」。提问已经落库、回答还没回来时取消，
            // 那条提问必须一起删掉 —— 否则历史里留下一条永远没有回答的提问。
            //
            // 这条曾经取决于「界面事后回库读最后一条 user 消息」能不能读对，
            // 而取消恰好落在插库之后、回调之前时它读不到 —— 于是提问残留。
            // 现在回滚由 ChatService 在插库的同一段代码里负责。
            val (service, _) = service(SuspendingProvider())
            val session = service.createSession("会话")
            val stored = CompletableDeferred<Long>()
            val job =
                launch {
                    service.send(
                        sessionId = session.id,
                        text = "会被取消的问题",
                        onUserMessageStored = { _, id -> stored.complete(id) },
                    )
                }
            val storedId = withTimeout(5_000) { stored.await() }
            job.cancelAndJoin()

            val left = service.messages(session.id)
            assertTrue("取消后不能留下提问：$left", left.none { it.id == storedId })
        }

    @Test
    fun regenerate_ofHistoricalAnswer_failsAndKeepsTheLaterConversation() =
        runBlocking {
            // 只有最后一条回答能重新生成。服务层实现是「删掉 target 及之后、再插新答案」，
            // 对历史中间某条重新生成 = 静默删除它之后的整段对话。
            val (service, _) = service()
            val session = service.createSession("会话")
            val dao = db.chatDao()
            val firstUser = dao.insertMessage(ChatMessageEntity(sessionId = session.id, role = "user", content = "第一问", createdAt = 1))
            val firstAnswer = dao.insertMessage(ChatMessageEntity(sessionId = session.id, role = "assistant", content = "第一答", createdAt = 2))
            val secondUser = dao.insertMessage(ChatMessageEntity(sessionId = session.id, role = "user", content = "第二问", createdAt = 3))
            val secondAnswer = dao.insertMessage(ChatMessageEntity(sessionId = session.id, role = "assistant", content = "第二答", createdAt = 4))

            val result = service.regenerate(session.id, firstAnswer)

            assertTrue("对历史中间的回答重新生成必须失败", result is ChatService.ChatResult.Failed)
            val kept = service.messages(session.id).map { it.id }
            assertEquals("之后的对话一条都不能少", listOf(firstUser, firstAnswer, secondUser, secondAnswer), kept)
        }

    @Test
    fun send_storesImageAttachmentAndRegenerateReusesIt() =
        runBlocking {
            // 重生成要发**同一张图**。图片来源是相册选择器给的临时 URI，
            // 不把字节存下来，重进应用后就再也取不到了。
            val provider = ToolProposingProvider()
            val (service, _) = service(provider)
            val session = service.createSession("看图")
            val image = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
            service.send(
                sessionId = session.id,
                text = "这是什么",
                attachments = listOf(OutgoingAttachment.Bytes("photo.jpg", image, "image/jpeg")),
            )

            val userMessage = service.messages(session.id).first { it.role == "user" }
            val attachment = service.attachmentsOfMessage(userMessage.id).single()
            assertEquals(ChatAttachment.Kind.Image, attachment.kind)
            val name = attachment.localName
            assertTrue("本地图片必须有落盘文件名", !name.isNullOrBlank())
            assertTrue("图必须真的落了盘", service.localAttachmentFile(name!!) != null)

            val assistantId = service.messages(session.id).last { it.role == "assistant" }.id
            service.regenerate(session.id, assistantId)
            // 重生成后那份字节仍然在：它属于**提问**，不属于回答
            assertTrue(service.localAttachmentFile(name) != null)
        }

    @Test
    fun deleteSession_removesItsAttachmentFiles() =
        runBlocking {
            val (service, _) = service()
            val session = service.createSession("看图")
            val image = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 9, 9)
            service.send(
                sessionId = session.id,
                text = "看图",
                attachments = listOf(OutgoingAttachment.Bytes("shot.jpg", image, "image/jpeg")),
            )
            val userMessage = service.messages(session.id).first { it.role == "user" }
            val name = service.attachmentsOfMessage(userMessage.id).single().localName!!
            assertTrue(service.localAttachmentFile(name) != null)

            service.deleteSession(session.id)
            // 记录没了、文件还在的话，应用目录会单调增长
            assertTrue("删会话必须一并删掉附件字节", service.localAttachmentFile(name) == null)
        }

    @Test
    fun regenerate_deletesLocalAttachmentsOfTheReplacedAnswer() =
        runBlocking {
            // 旧回答带的本地附件（AI 生成的文件）属于旧回答：重新生成成功替换掉它之后，
            // 这些字节没有任何行再引用，必须一并清理，否则应用目录会单调增长。
            val provider = SendFileThenAnswerProvider()
            val (service, _) = service(provider, tools = listOf(SendFileTool()))
            val session = service.createSession("写个文件")
            service.send(session.id, "写个文件")

            val oldAnswer = service.messages(session.id).last { it.role == "assistant" }
            val oldAttachment = service.attachmentsOfMessage(oldAnswer.id).single()
            val oldLocalName = oldAttachment.localName
            assertTrue("回答应带本地附件", !oldLocalName.isNullOrBlank())
            assertTrue("附件字节应已落盘", service.localAttachmentFile(oldLocalName!!) != null)

            val result = service.regenerate(session.id, oldAnswer.id)
            assertTrue("重新生成应成功：$result", result is ChatService.ChatResult.Success)
            assertTrue("旧回答的附件字节必须随替换清理", service.localAttachmentFile(oldLocalName) == null)
            val newMessages = service.messages(session.id)
            // 重新生成那一轮由提供方直接给答案；旧回答之前的工具行保留，但旧回答本身已换掉
            assertTrue("旧回答应已从历史里消失", newMessages.none { it.id == oldAnswer.id })
            val newAnswer = newMessages.last { it.role == "assistant" }
            assertTrue("新回答不应保留旧附件行", service.attachmentsOfMessage(newAnswer.id).isEmpty())
        }

    @Test
    fun regenerate_keepsTheOldAnswerWhenTheRequestFails() =
        runBlocking {
            // 请求失败时**不能**丢掉原来的回答。
            // 先删再问的话，用户点一下「重新生成」、恰好断网，上一轮答案就永久没了。
            val failing = FailingProvider()
            val (service, _) = service(failing)
            val session = service.createSession("你好")
            // 先正常存一条问答（用另一个能成功的提供方）
            val (okService, _) = service(FakeProvider(answers = mutableListOf("原来的答案")))
            okService.send(session.id, "你好")
            val assistantId = okService.messages(session.id).last { it.role == "assistant" }.id

            // 用会失败的提供方重生成
            val result = service.regenerate(session.id, assistantId)
            assertTrue("这次必须报失败", result is ChatService.ChatResult.Failed)
            // 旧回答必须原样还在
            val messages = okService.messages(session.id)
            assertTrue("失败后旧回答不能被删", messages.any { it.content == "原来的答案" })
        }

    @Test
    fun regenerate_replacesOldAnswerOnlyAfterSuccess() =
        runBlocking {
            // 成功时旧回答要被替换掉，而不是与新回答并存 ——
            // 并存会让下一轮上下文里出现两个答案，模型开始做「补充说明」。
            val provider = FakeProvider(answers = mutableListOf("旧答案", "新答案"))
            val (service, _) = service(provider)
            val session = service.createSession("你好")
            service.send(session.id, "你好")
            val assistantId = service.messages(session.id).last { it.role == "assistant" }.id

            service.regenerate(session.id, assistantId)

            val answers = service.messages(session.id).filter { it.role == "assistant" }
            assertEquals("旧答案必须被替换", 1, answers.size)
            assertEquals("新答案", answers.single().content)
        }

    /**
     * 重新生成时，上一轮的**工具输出**不能留在请求上下文里。
     *
     * ### 为什么
     * 旧工具输出排在旧回答**之前**，用 id 边界（`beforeId`）挡不住。
     * 留着它，重新生成后的历史变成「提问 → 旧工具输出 → 新回答」，
     * 而那条输出对应的 assistant tool_calls 是装配时**合成**的、参数为空 ——
     * 模型会以为自己已经查过工具，并据此给出基于**已作废**数据的答案。
     */
    @Test
    fun regenerate_excludesThePreviousRoundToolOutputFromTheRequest() =
        runBlocking {
            val provider = ToolThenAnswerRecordingProvider()
            val (service, _) = service(provider)
            val session = service.createSession("查一下")

            // 第一轮：提议工具 → 工具输出落库 → 给答案
            service.send(session.id, "查一下")
            val toolMessages = service.messages(session.id).filter { it.role == "tool" }
            assertEquals("第一轮应当有一次工具输出", 1, toolMessages.size)
            val assistantId = service.messages(session.id).last { it.role == "assistant" }.id

            // 重新生成：请求上下文里不能再有那条旧工具输出
            provider.requests.clear()
            service.regenerate(session.id, assistantId)

            val historyContents = provider.requests.flatMap { it.history }.map { it.content }
            assertTrue(
                "重新生成的上下文里不能有上一轮的工具输出，实际历史: $historyContents",
                historyContents.none { it.contains(toolMessages.single().content.take(40)) },
            )
        }

    /**
     * 重新生成后，提问仍然要在请求里。
     *
     * 排除了旧工具输出，不能把本轮提问也一起排掉 ——
     * 模型看不到问题就会答非所问。
     */
    @Test
    fun regenerate_keepsTheUserQuestionInTheRequest() =
        runBlocking {
            val provider = RecordingProvider()
            val (service, _) = service(provider)
            val session = service.createSession("这个问题")
            service.send(session.id, "这个问题")
            val assistantId = service.messages(session.id).last { it.role == "assistant" }.id

            provider.requests.clear()
            service.regenerate(session.id, assistantId)

            val allContents =
                provider.requests.flatMap { request ->
                    request.history.map { it.content } + listOfNotNull(request.inputText)
                }
            assertTrue(
                "重新生成的请求里必须有本轮提问",
                allContents.any { it.contains("这个问题") },
            )
        }

    /**
     * 记忆与人格互相独立：换人格不改变注入的记忆。
     *
     * 用户对「作用域」的定义是「两个插件，互不影响」—— 所以这里没有
     * 「某份人格的记忆」这种东西。这个测试钉住的是**独立性本身**：
     * 如果哪天有人把记忆挂到人格下面，这里会红。
     */
    @Test
    fun memoryInjectionIsIndependentOfTheActivePersona() =
        runBlocking {
            val provider = RecordingProvider()
            val (service, _) = service(provider)
            val session = service.createSession("进度")

            MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = true))
            MemoryStore(context).addEntry("用户在做 PJM")
            AiPersonaStore(context).save(
                AiPersonaBook(
                    personas =
                        listOf(
                            AiPersona(id = "a", name = "A", prompt = "用一句话回答"),
                            AiPersona(id = "b", name = "B", prompt = "详细展开"),
                        ),
                    defaultId = "a",
                ),
            )

            service.setSessionPersona(session.id, "a")
            service.send(session.id, "PJM 进度")
            service.setSessionPersona(session.id, "b")
            service.send(session.id, "PJM 进度")

            assertEquals(2, provider.requests.size)
            val first = provider.requests[0]
            val second = provider.requests[1]
            val memoryBlock = { request: AiRequest ->
                request.history.map { it.content }.first { it.contains("【相关记忆】") }
            }
            assertEquals(
                "换人格之后，注入的记忆块必须一字不差",
                memoryBlock(first),
                memoryBlock(second),
            )
            assertTrue("人格 A 应该生效", first.prompt.contains("用一句话回答"))
            assertTrue("人格 B 应该生效", second.prompt.contains("详细展开"))
        }

    /**
     * 状态标记会进请求，清掉之后立刻消失。
     *
     * 「清掉」这条不能省：只在内存里过滤、库里还留着的话，
     * 用户点了「全部清掉」，下一轮语气照旧 —— 而界面上已经显示为空。
     */
    @Test
    fun moodStateIsInjectedOnlyWhenProvided() =
        runBlocking {
            val provider = RecordingProvider()
            val (service, _) = service(provider)
            val session = service.createSession("状态")
            val mood = MoodState(label = "疲惫", tone = "安慰", confidence = 0.8, createdAt = System.currentTimeMillis())
            service.send(session.id, "今天有点累", mood = mood)
            val withMood =
                provider.requests
                    .last()
                    .history
                    .map { it.content }
            assertTrue(
                "判断必须进请求, 实际: " + withMood,
                withMood.any { it.contains("【推断的语气】") && it.contains("疲惫") },
            )
            assertTrue(
                "必须标明是推断、可能不准",
                withMood.any { it.contains("可能不准") },
            )

            // 不传 mood：不再注入，而不是沿用上一次
            service.send(session.id, "好点了")
            val without =
                provider.requests
                    .last()
                    .history
                    .map { it.content }
            assertFalse(
                "没传判断时不能注入, 实际: " + without,
                without.any { it.contains("【推断的语气】") },
            )
        }
}
