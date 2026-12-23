package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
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
import com.dhhxfggg.pjm.domain.ai.ChatImageStore
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.search.SearchAccessResolver
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.CapabilityPack
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 工具执行前的审批流程。
 *
 * ### 这条流程要保证什么
 *
 * 1. 闸门裁决成「要问一次」时，工具**不执行**，直到用户答应；
 * 2. 用户答应后才执行；
 * 3. 用户拒绝时不执行，并把「用户没批准」回给模型；
 * 4. 拒绝要**如实落库**（`toolStatus = denied`）—— 用户在聊天流里看得见。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolApprovalFlowTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase

    /** 记录有没有真的被执行过 */
    private var executed = false

    private class ApprovalTool : AiTool {
        var executed: Boolean = false

        override val name: String = "write_cabinet_file"
        override val description: String = "写文件"
        override val actionClass: AiActionClass = AiActionClass.WRITE_CONTENT
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            executed = true
            return ToolEnvelope.Ok(toolName = name, payload = textPayload("写好了"))
        }
    }

    private class ToolProposingProvider : AiProvider {
        override val id: String = "proposer"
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
            round++
            return if (round == 1) {
                AiResult.Success(
                    text = "",
                    providerId = id,
                    toolCalls = listOf(AiToolCall(id = "c1", name = "write_cabinet_file", arguments = "{\"path\":\"docs/a.txt\"}")),
                )
            } else {
                onDelta("完成了")
                AiResult.Success("完成了", id)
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

    private fun service(tool: AiTool): ChatService {
        val registry = AiProviderRegistry()
        registry.register(ToolProposingProvider())
        val toolRegistry = AiToolRegistry()
        toolRegistry.register(
            object : CapabilityPack {
                override val id: String = "test"
                override val tools: List<AiTool> = listOf(tool)
            },
        )
        // 只有「改」这一类是「每次询问」，其余拒绝或放行都不影响这条流程
        val policyStore = AgentPolicyStore(context)
        runBlocking {
            policyStore.save(
                AgentPolicy(
                    read = AgentPolicy.Access.Allow,
                    modify = AgentPolicy.Access.Ask,
                    search = AgentPolicy.Access.Allow,
                    delete = AgentPolicy.Access.Deny,
                ),
            )
        }
        return ChatService(
            chatDao = db.chatDao(),
            providerRegistry = registry,
            toolRegistry = toolRegistry,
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
    }

    @Test
    fun approvalIsRequestedAndToolRunsOnlyAfterConsent() =
        runBlocking {
            val tool = ApprovalTool()
            val service = service(tool)
            val session = service.createSession("写个文件")

            // 发起请求，但不等待 —— 它会挂在审批上
            val job = async { service.send(session.id, "写个文件") }

            // 等到审批请求出现
            var waited = 0
            while (service.pendingApproval.value == null && waited < 200) {
                delay(10)
                waited++
            }
            val request = service.pendingApproval.value
            assertNotNull("闸门裁决成「要问一次」时必须出现审批请求", request)
            assertEquals("write_cabinet_file", request!!.toolName)
            // description/impact 是可延迟本地化的 UiText：在中文界面下解析后断言目标与影响说明可见
            val description = request.description.asString(context)
            val impact = request.impact.asString(context)
            assertTrue(
                "审批卡必须显示具体对象，实际：$description",
                description.contains("docs/a.txt"),
            )
            assertTrue("审批请求要说明影响", impact.isNotBlank())
            assertTrue("批准之前工具不能执行", !tool.executed)

            // 用户允许
            service.respondToApproval(approved = true)
            job.await()

            assertTrue("允许之后工具必须执行", tool.executed)
            assertNull("审批完成后不应再有待批请求", service.pendingApproval.value)
        }

    @Test
    fun rejectionPreventsExecutionAndIsRecorded() =
        runBlocking {
            val tool = ApprovalTool()
            val service = service(tool)
            val session = service.createSession("写个文件")

            val job = async { service.send(session.id, "写个文件") }

            var waited = 0
            while (service.pendingApproval.value == null && waited < 200) {
                delay(10)
                waited++
            }
            assertNotNull("必须先出现审批请求", service.pendingApproval.value)

            // 用户拒绝
            service.respondToApproval(approved = false)
            job.await()

            assertTrue("拒绝之后工具不能执行", !tool.executed)
            val toolMessages = service.messages(session.id).filter { it.role == "tool" }
            assertTrue(
                "被拒绝的那次调用必须如实标成 denied",
                toolMessages.any { it.toolStatus == "denied" },
            )
        }

    @Test
    fun approvalFromAnotherSessionIsIgnored() =
        runBlocking {
            val tool = ApprovalTool()
            val service = service(tool)
            val session = service.createSession("写个文件")
            val job = async { service.send(session.id, "写个文件") }

            var waited = 0
            while (service.pendingApproval.value == null && waited < 200) {
                delay(10)
                waited++
            }
            assertNotNull("必须先出现审批请求", service.pendingApproval.value)

            // 另一个会话的界面不能批准这个不可逆操作
            service.respondToApproval(approved = true, sessionId = "another-session")
            delay(50)
            assertNotNull("跨会话的批准必须被忽略，待批请求仍在", service.pendingApproval.value)
            assertFalse("跨会话的批准不能让工具执行", tool.executed)

            service.respondToApproval(approved = true, sessionId = session.id)
            job.await()
            assertTrue("本会话批准后工具才执行", tool.executed)
        }
}
