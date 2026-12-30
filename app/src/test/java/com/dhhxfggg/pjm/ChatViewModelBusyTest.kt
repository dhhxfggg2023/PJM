package com.dhhxfggg.pjm

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.repository.FileRepositoryImpl
import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiFileUploader
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.CabinetFileLocator
import com.dhhxfggg.pjm.domain.ai.ChatAttachmentStore
import com.dhhxfggg.pjm.domain.ai.ChatContextBudgetStore
import com.dhhxfggg.pjm.domain.ai.ChatImageStore
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.ChatSessionControls
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelStore
import com.dhhxfggg.pjm.domain.ai.digest.OneShotCompletion
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestService
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidateStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryConsolidator
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.mood.MoodAnalyzer
import com.dhhxfggg.pjm.domain.ai.search.SearchAccessResolver
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 一轮对话结束后，界面必须回到「空闲态」。
 *
 * ### 为什么这条断言值得单列一个测试
 * 这条状态被漏掉的后果**不是**「少了个转圈」，而是聊天直接不能用：
 * 输入栏按 `isBusy` 决定显示「发送」还是「停止」，按 `isBusy` 决定
 * 发出去的消息是「新一轮」还是「插话」。卡在 true 时用户看到的是一个停止键，
 * 按下去走的是插话分支 —— 消息塞进待发队列、取消一个早就结束的 job，
 * 表现为**「发出去的消息永远没有回答」**。
 *
 * 这个 bug 不会抛异常、不会打日志，只是从此以后每条消息都石沉大海，
 * 所以只能靠测试钉住。断言写的是**用户视角**：
 * 发一条 → 有回答 → 再发一条 → 还有回答。中间任何一环把状态卡住，第二条就没了。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatViewModelBusyTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var viewModel: ChatViewModel

    /** 假提供方：只回一句可预测的答案，不联网 */
    private class FakeProvider : AiProvider {
        override val id: String = "fake"

        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult = AiResult.Success("答案", id)

        override suspend fun generateStreaming(
            request: AiRequest,
            onDelta: (String) -> Unit,
            toolsJson: String?,
        ): AiResult {
            onDelta("答案")
            return AiResult.Success("答案", id)
        }
    }

    /** 假工具：只是让注册表非空 —— 装配请求时会枚举能力清单 */
    private class FakeTool : AiTool {
        override val name: String = "list_cabinet"
        override val description: String = "列出文件"
        override val actionClass: AiActionClass = AiActionClass.READ_META
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope = ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
    }

    /** 可控的假提供方：送出第一段增量后挂起，等测试放行才返回完整答案 */
    private class GatedProvider(
        private val started: CompletableDeferred<Unit>,
        private val release: CompletableDeferred<Unit>,
    ) : AiProvider {
        override val id: String = "gated"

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
            onDelta("半截")
            started.complete(Unit)
            release.await()
            return AiResult.Success("完整回答", id)
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        buildViewModel(FakeProvider())
    }

    /** 用给定提供方重建 ChatService 与 ChatViewModel（每个用例只调用一次） */
    private fun buildViewModel(provider: AiProvider): ChatService {
        val providers = AiProviderRegistry()
        providers.register(provider)
        // 策略用「全部静默放行」：默认策略下写/删类操作会挂起等用户批准，
        // 而这些测试不测审批流程。
        val policyStore = AgentPolicyStore(context)
        runBlocking {
            policyStore.save(
                AgentPolicy(
                    read = AgentPolicy.Access.Allow,
                    modify = AgentPolicy.Access.Allow,
                    search = AgentPolicy.Access.Allow,
                    delete = AgentPolicy.Access.Deny,
                ),
            )
        }
        val service =
            ChatService(
                chatDao = db.chatDao(),
                providerRegistry = providers,
                toolRegistry = registryWith(FakeTool()),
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
        viewModel =
            ChatViewModel(
                service,
                AiProviderStore(context),
                AiPersonaStore(context),
                FileRepositoryImpl(
                    context = context,
                    fileDao = db.fileDao(),
                    takeoverJobDao = db.takeoverJobDao(),
                ),
                // 摘要默认关着，这个测试不碰它
                SessionDigestService(
                    db.chatDao(),
                    SessionDigestStore(context),
                    AiTaskModelStore(context),
                    OneShotCompletion(context, AiProviderStore(context)),
                ),
                MemoryStore(context),
                MoodAnalyzer(
                    db.chatDao(),
                    AiTaskModelStore(context),
                    OneShotCompletion(context, AiProviderStore(context)),
                ),
                MemoryConsolidator(
                    db.chatDao(),
                    MemoryStore(context),
                    MemoryCandidateStore(context),
                    AiTaskModelStore(context),
                    OneShotCompletion(context, AiProviderStore(context)),
                ),
                ChatSessionControls(db.chatDao()),
            )
        return service
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** 让主 Looper 队列里已排队的任务跑完（Robolectric 的 PAUSED 模式必须显式 idle） */
    private fun flush() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** 轮询等待条件成立：主线程只负责 idle 主 Looper 与让出 CPU */
    private fun waitUntil(
        timeoutMs: Long = 10_000,
        predicate: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            flush()
            if (predicate()) return true
            Thread.sleep(20)
        }
        flush()
        return predicate()
    }

    @Test
    fun regularCompletion_returnsToIdle() {
        viewModel.send("你好")

        assertTrue("发送后应处于生成中", viewModel.state.value.isBusy)
        assertTrue(
            "一轮正常结束后必须回到空闲态，否则输入栏会一直显示停止键",
            waitUntil { viewModel.state.value.messages.size == 2 && !viewModel.state.value.isBusy },
        )
        assertFalse("结束后不应残留生成中标记", viewModel.state.value.isBusy)
    }

    /** 还没有会话时选好的人格只暂存在内存，refresh（回到前台）不得把它抹成默认。 */
    @Test
    fun stagedPersonaSurvivesRefreshBeforeFirstMessage() {
        val staged = "staged-persona-id"
        viewModel.setSessionPersona(staged)
        assertTrue(waitUntil { viewModel.state.value.sessionPersonaId == staged })
        viewModel.refresh()
        Thread.sleep(300)
        flush()
        assertEquals("回到前台后暂存人格必须保留", staged, viewModel.state.value.sessionPersonaId)
    }

    /** 新建会话后，较早发起的旧会话回读即使迟到，也不能覆盖当前空会话状态。 */
    @Test
    fun staleSessionLoadCannotOverwriteNewerSession() {
        val service = buildViewModel(FakeProvider())
        val first = runBlocking { service.createSession("第一个会话") }
        val second = runBlocking { service.createSession("第二个会话") }
        // 打开 A 后立刻新建：A 的回读协程被取消/代次过期，不得把会话写回界面。
        viewModel.openSession(first.id)
        viewModel.newSession()
        Thread.sleep(400)
        flush()
        val afterSwitch = viewModel.state.value
        assertNull("旧会话回读不得覆盖新建会话", afterSwitch.sessionId)
        assertTrue("新会话消息应为空", afterSwitch.messages.isEmpty())
        // 再打开 B 应正常加载。
        viewModel.openSession(second.id)
        assertTrue(waitUntil { viewModel.state.value.sessionId == second.id })
    }

    @Test
    fun rememberStaysOffUntilTheMasterSwitchIsOn() {
        // 默认关着：不产生草稿。按钮在界面上也不会出现（同一个开关）。
        assertFalse("记忆没开时不该接受「记住这条」", viewModel.offerRemember("这句话"))
        assertNull(viewModel.state.value.memoryDraft)

        runBlocking { MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = true)) }
        assertTrue(
            "打开总开关后应当立刻可用（设置是热流，不必退出重进）",
            waitUntil { viewModel.state.value.memoryEnabled },
        )
        assertTrue(viewModel.offerRemember("这句话"))
        assertEquals("这句话", viewModel.state.value.memoryDraft)

        // 超长内容按记忆上限截断：一条记忆是索引，不是原文
        viewModel.cancelRemember()
        assertTrue(viewModel.offerRemember("长".repeat(500)))
        val truncated = viewModel.state.value.memoryDraft
        assertEquals(MemoryEntry.MAX_TEXT_CHARS, truncated?.length)
    }

    @Test
    fun secondSendAfterCompletion_isNotSwallowedAsInterrupt() {
        viewModel.send("第一问")
        assertTrue("第一轮应有回答且回到空闲态", waitUntil { viewModel.state.value.messages.size == 2 && !viewModel.state.value.isBusy })

        // 若上一轮没回到空闲态，这一次会被当成「插话」：
        // 消息进待发队列、取消一个已经结束的 job —— 界面上永远等不到回答。
        viewModel.send("第二问")
        assertTrue(
            "正常结束后的下一条消息必须真的发出去并得到回答",
            waitUntil { viewModel.state.value.messages.size == 4 },
        )
        val stored = viewModel.state.value.messages
        val userQuestions = stored.count { it.role == ChatViewModel.ROLE_USER }
        assertEquals("两条提问都应在历史里", 2, userQuestions)
    }

    @Test
    fun switchingSessionDuringGeneration_doesNotLeakOldOutputOrOverwriteNewSession() {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val service = buildViewModel(GatedProvider(started, release))

        val existing = runBlocking { service.createSession("旧会话") }
        runBlocking {
            db.chatDao().insertMessage(
                ChatMessageEntity(sessionId = existing.id, role = "user", content = "旧问题", createdAt = 1),
            )
        }
        viewModel.openSession(existing.id)
        assertTrue(
            "打开旧会话后应显示它的历史消息",
            waitUntil { viewModel.state.value.sessionId == existing.id && viewModel.state.value.messages.size == 1 },
        )

        viewModel.send("正在生成的提问")
        assertTrue("请求应已进入提供方", waitUntil { started.isCompleted })
        assertTrue("流式气泡应已收到第一段", waitUntil { viewModel.streaming.value == "半截" })

        // 切换会话：旧轮必须立刻结束，已收到的半截内容不能跟着进入新会话。
        viewModel.newSession()
        assertTrue("新会话应处于空闲态", waitUntil { !viewModel.state.value.isBusy })
        assertEquals("新会话不能显示旧会话的流式内容", "", viewModel.streaming.value)
        val freshState = viewModel.state.value
        assertTrue(
            "新会话消息列表应为空",
            freshState.messages.isEmpty(),
        )

        // 让旧轮迟到完成：它不能再改动新会话的界面状态。
        release.complete(Unit)
        repeat(20) {
            Thread.sleep(25)
            flush()
        }
        assertEquals("旧轮迟到完成后流式内容仍不能出现在新会话", "", viewModel.streaming.value)
        val lateState = viewModel.state.value
        assertTrue(
            "旧轮迟到完成不能把旧会话消息写回新会话",
            lateState.messages.isEmpty(),
        )

        // 用户已切走，旧会话里也不该留下那条没有回答的提问。
        val oldMessages = runBlocking(Dispatchers.IO) { service.messages(existing.id) }
        assertEquals("被切走的旧轮应从旧会话回滚", 1, oldMessages.size)
        assertEquals("旧问题", oldMessages.single().content)
    }
}
