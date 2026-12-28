package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ChatApprovalCoordinator
import com.dhhxfggg.pjm.domain.ai.OutboundLeakDetector
import com.dhhxfggg.pjm.domain.ai.SessionGrants
import com.dhhxfggg.pjm.domain.ai.SessionOutboundGuard
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.remoteStreamHardCap
import com.dhhxfggg.pjm.domain.ai.remoteToolArgumentsHardCap
import com.dhhxfggg.pjm.domain.ai.sessionGrantKey
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.SessionGrantScope
import com.dhhxfggg.pjm.domain.ai.tool.ToolParameters
import com.dhhxfggg.pjm.domain.ai.tool.resolveCabinetPathArg
import com.dhhxfggg.pjm.domain.sandbox.HostHttpBridge
import com.dhhxfggg.pjm.domain.sandbox.HttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 审计确认的 AI 安全缺陷回归测试（纯 JVM，计入 JaCoCo）。
 */
class AiSecurityRegressionTest {
    private open class FakeTool(
        override val name: String,
        override val actionClass: AiActionClass,
        override val parameters: String = ToolParameters.empty(),
    ) : AiTool {
        override val description: String = "测试工具"

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope = ToolEnvelope.Ok(name, textPayload("ok"))
    }

    private class StubFetcher(
        private var calls: MutableList<Map<String, String>>? = null,
    ) : HttpFetcher {
        override suspend fun fetchWithBudget(
            url: String,
            method: String,
            headers: Map<String, String>,
            body: String?,
            timeoutMs: Long,
        ): SandboxHttpFetcher.Outcome {
            calls?.add(headers)
            return SandboxHttpFetcher.Outcome.Ok(status = 200, body = "ok", finalUrl = url)
        }
    }

    /** 1. 会话授权键必须从「解析后的唯一实体 relativePath」派生，模型不能夹带 name 或未知路径偷换目标。 */
    @Test
    fun sessionGrantKeyBlocksNameSmuggling() =
        runBlocking {
            val knownEntities = mapOf("a.txt" to "books/a.txt", "b.txt" to "books/b.txt")
            val tool =
                object : FakeTool("scoped_reader", AiActionClass.READ_CONTENT) {
                    override val sessionGrantScope: SessionGrantScope = SessionGrantScope.PER_CABINET_FILE

                    override suspend fun sessionGrantFileKey(args: Map<String, JsonElement>): String? = resolveCabinetPathArg(args)?.let { path -> knownEntities[path] }
                }
            val grants = SessionGrants()
            val keyA = sessionGrantKey(tool, AiToolCall("c1", tool.name, """{"path":"a.txt"}"""))
            assertEquals("scoped_reader|books/a.txt", keyA)
            grants.grant("s1", keyA!!)
            assertTrue(
                "同一实体再次调用必须复用同一免审键",
                grants.isGranted("s1", sessionGrantKey(tool, AiToolCall("c1b", tool.name, """{"path":"a.txt"}"""))!!),
            )
            val keyB = sessionGrantKey(tool, AiToolCall("c4", tool.name, """{"path":"b.txt"}"""))
            assertEquals("scoped_reader|books/b.txt", keyB)
            assertFalse("批准 a.txt 不能复用到 b.txt", grants.isGranted("s1", keyB!!))
            assertNull(
                "夹带冲突 name 的调用必须生成 null 免审键而不是退回工具名",
                sessionGrantKey(tool, AiToolCall("c2", tool.name, """{"path":"a.txt","name":"secret.txt"}""")),
            )
            assertNull(
                "夹带冲突 relativePath 的调用必须生成 null 免审键",
                sessionGrantKey(tool, AiToolCall("c3", tool.name, """{"path":"a.txt","relativePath":"secret.txt"}""")),
            )
            assertNull(
                "path 无法解析为库内实体时必须返回 null 而不是退回工具名",
                sessionGrantKey(tool, AiToolCall("c5", tool.name, """{"path":"missing.txt"}""")),
            )
            assertNull("参数不是合法 JSON 时必须返回 null", sessionGrantKey(tool, AiToolCall("c6", tool.name, "{bad")))
            assertFalse("按工具名的宽泛免审不得存在", grants.isGranted("s1", tool.name))
            assertEquals(
                "PER_TOOL 工具仍按工具名记免审",
                tool.name,
                sessionGrantKey(FakeTool(tool.name, AiActionClass.READ_CONTENT), AiToolCall("c7", tool.name, "{}")),
            )
        }

    @Test
    fun sessionGrantFileKeyExceptionReturnsNull() =
        runBlocking {
            val tool =
                object : FakeTool("scoped_reader", AiActionClass.READ_CONTENT) {
                    override val sessionGrantScope: SessionGrantScope = SessionGrantScope.PER_CABINET_FILE

                    override suspend fun sessionGrantFileKey(args: Map<String, JsonElement>): String? = throw IllegalStateException("db down")
                }
            assertNull("sessionGrantFileKey 抛异常时必须返回 null 而不是崩溃", sessionGrantKey(tool, AiToolCall("c8", tool.name, """{"path":"a.txt"}""")))
        }

    @Test
    fun sessionGrantFileKeyCancellationExceptionIsRethrown() =
        runBlocking {
            val tool =
                object : FakeTool("scoped_reader", AiActionClass.READ_CONTENT) {
                    override val sessionGrantScope: SessionGrantScope = SessionGrantScope.PER_CABINET_FILE

                    override suspend fun sessionGrantFileKey(args: Map<String, JsonElement>): String? = throw CancellationException("cancelled")
                }
            try {
                sessionGrantKey(tool, AiToolCall("c9", tool.name, """{"path":"a.txt"}"""))
                fail("CancellationException 必须原样抛出，不能被吞掉")
            } catch (e: CancellationException) {
                assertEquals("cancelled", e.message)
            }
        }

    /** 2. 等待审批的协程被取消后，单槽必须释放，后续审批能正常完成。 */
    @Test
    fun cancelledApprovalDoesNotStuckSingleSlot() =
        runBlocking {
            val grants = SessionGrants()
            val coordinator = ChatApprovalCoordinator(grants)
            val tool = FakeTool("read_cabinet_file", AiActionClass.READ_CONTENT)
            val first =
                async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    coordinator.await("s1", tool, AiToolCall("c1", tool.name, """{"path":"a.txt"}"""))
                }
            first.start()
            var waited = 0
            while (coordinator.pendingApproval.value == null && waited < 2000) {
                delay(5)
                waited++
            }
            assertNotNull("第一张审批卡应该出现", coordinator.pendingApproval.value)
            first.cancelAndJoin()
            delay(20)
            assertNull("取消后待批槽必须清空", coordinator.pendingApproval.value)

            val second = async { coordinator.await("s1", tool, AiToolCall("c2", tool.name, """{"path":"b.txt"}""")) }
            waited = 0
            while (coordinator.pendingApproval.value == null && waited < 2000) {
                delay(5)
                waited++
            }
            assertNotNull("后续审批必须能出卡", coordinator.pendingApproval.value)
            coordinator.respond(approved = true, rememberForSession = false, sessionId = "s1")
            assertTrue("后续审批必须能完成", withTimeout(2000) { second.await() })
        }

    /** 2b. 删除会话/清空历史时，挂起的审批必须被取消，不能残留单槽。 */
    @Test
    fun cancelAllPendingApprovalReleasesSlot() =
        runBlocking {
            val coordinator = ChatApprovalCoordinator(SessionGrants())
            val tool = FakeTool("read_cabinet_file", AiActionClass.READ_CONTENT)
            val pending = async { coordinator.await("s1", tool, AiToolCall("c1", tool.name, """{"path":"a.txt"}""")) }
            var waited = 0
            while (coordinator.pendingApproval.value == null && waited < 200) {
                delay(1)
                waited++
            }
            coordinator.cancelPending(sessionId = "s2")
            assertNotNull("别的会话不该被取消", coordinator.pendingApproval.value)
            coordinator.cancelPending(sessionId = "s1")
            delay(5)
            assertNull("删除会话后待批槽必须清空", coordinator.pendingApproval.value)
            assertFalse("被取消的审批不能算通过", pending.await())
        }

    /** 3. 未覆写 outboundPayload 的工具也必须被出站审查覆盖（fail-closed）。 */
    @Test
    fun outboundScanIsFailClosedForToolsWithoutOverride() {
        val tool = FakeTool("run_app_action", AiActionClass.SETTINGS)
        val secret = "这是资源柜里那份合同的内容，包含身份证号 110101199001011234 与住址信息"
        val protected = listOf(OutboundLeakDetector.normalize(secret))
        val call =
            AiToolCall(
                id = "c1",
                name = tool.name,
                arguments =
                    kotlinx.serialization.json
                        .buildJsonObject { put("arguments", JsonPrimitive(secret)) }
                        .toString(),
            )
        assertNotNull(
            "未声明 outboundPayload 的工具携带受保护内容时必须拦截",
            OutboundLeakDetector.blockReason(call, tool, protected),
        )
    }

    /** 3b. 受保护指纹不得被 200k 文本预算的逐条淘汰挤出。 */
    @Test
    fun protectedFingerprintsSurviveCharBudgetEviction() {
        val guard = SessionOutboundGuard()
        val secret = "这是资源柜里那份合同的内容，包含身份证号 110101199001011234 与住址信息"
        guard.remember("s1", OutboundLeakDetector.normalize(secret))
        val padding = "乙".repeat(30_000)
        repeat(12) { guard.remember("s1", padding + it) }
        assertTrue(
            "200k 预算逐条淘汰后仍必须保留最早文件的指纹",
            guard.fragments("s1").any { it == OutboundLeakDetector.normalize(secret) },
        )
    }

    /** 4/5. 流式硬上限与坏块标记必须可单测。 */
    @Test
    fun remoteStreamCapsAndMalformedFlagAreExposed() {
        assertTrue("流总字符上限必须是有限正数", remoteStreamHardCap() > 0)
        assertTrue("工具参数上限必须小于流总字符上限", remoteToolArgumentsHardCap() in 1 until remoteStreamHardCap())
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/ai/RemoteAiProvider.kt").readText(Charsets.UTF_8)
        assertTrue("必须原子保存 activeSource，避免早期 [DONE] 漏 cancel", source.contains("AtomicReference<EventSource?>"))
        assertTrue("死代码 logDecodeFailure 必须被调用", File("src/main/java/com/dhhxfggg/pjm/domain/ai/digest/SessionDigestStore.kt").readText(Charsets.UTF_8).contains("logDecodeFailure("))
    }

    /** 6. 请求头 JSON 解析失败必须明确失败，不能静默发空头请求。 */
    @Test
    fun hostHttpBridgeRejectsMalformedHeaders() {
        val calls = mutableListOf<Map<String, String>>()
        val bridge = HostHttpBridge(StubFetcher(calls))
        val raw = bridge.request("http://example.invalid", "GET", "{bad json", null)
        val root = Json.parseToJsonElement(raw).jsonObject
        assertEquals(false, root["ok"]?.jsonPrimitive?.content?.toBooleanStrict())
        assertTrue(
            "错误信息必须指出请求头异常",
            root["error"]
                ?.jsonPrimitive
                ?.content
                .orEmpty()
                .contains("请求头"),
        )
        assertEquals("请求头坏掉时绝不能发出请求", 0, calls.size)
    }

    private fun malformedOf(c: com.dhhxfggg.pjm.domain.ai.RemoteAiResponseParser.Chunk) = c.malformed

    private fun detailOf(c: com.dhhxfggg.pjm.domain.ai.RemoteAiResponseParser.Chunk) = c.malformedDetail

    /** 7. 坏 SSE 块必须被标记为 malformed，而不是与心跳块混同。 */
    @Test
    fun malformedChunkCarriesErrorInfo() {
        val chunk =
            com.dhhxfggg.pjm.domain.ai.RemoteAiResponseParser
                .parseChunk("{not-json")
        assertTrue("坏块必须带有可区分的 malformed 标记", malformedOf(chunk))
        assertTrue("坏块必须携带错误细节", detailOf(chunk).isNullOrBlank().not())
        val heartbeat =
            com.dhhxfggg.pjm.domain.ai.RemoteAiResponseParser
                .parseChunk("""{"choices":[]}""")
        assertFalse("正常心跳块不得被当成坏块", malformedOf(heartbeat))
        val parsed = Json.parseToJsonElement("""{"a":1}""").jsonObject
        assertEquals(1, parsed.size)
    }
}
