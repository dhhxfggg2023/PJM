package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ChatApprovalCoordinator
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.ChatToolRunner
import com.dhhxfggg.pjm.domain.ai.SessionGrants
import com.dhhxfggg.pjm.domain.ai.SessionOutboundGuard
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.PolicyGate
import com.dhhxfggg.pjm.domain.ai.sessionGrantKey
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.BookSummaryTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetReadFileTool
import com.dhhxfggg.pjm.domain.ai.tool.CapabilityPack
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * S04 会话免审键与实体路径绑定契约：批准读 A 不等于允许静默读 B，解析不出实体绝不退回工具名。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SessionGrantBindingTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun entity(
        relativePath: String,
        name: String = relativePath.substringAfterLast('/'),
    ) = FileEntity(
        relativePath = relativePath,
        name = name,
        size = 32L,
        category = "texts",
        lastModified = 1_700_000_000_000L,
        isImage = false,
        extension = "txt",
        contentHash = null,
    )

    private fun repositoryOf(files: List<FileEntity>): FileRepository =
        Proxy.newProxyInstance(
            FileRepository::class.java.classLoader,
            arrayOf(FileRepository::class.java),
        ) { _, method, methodArgs ->
            when (method.name) {
                "getFileByPath" -> files.firstOrNull { it.relativePath == methodArgs?.get(0) }
                "getFileByName" -> files.firstOrNull { it.name == methodArgs?.get(0) }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as FileRepository

    private fun writeVaultText(
        relativePath: String,
        text: String,
    ) {
        val file = CabinetPaths.getFileByRelativePath(context, relativePath)
        file.parentFile?.mkdirs()
        file.writeText(text, Charsets.UTF_8)
    }

    private fun call(
        id: String,
        name: String,
        arguments: String,
    ) = AiToolCall(id = id, name = name, arguments = arguments)

    private class PerToolContentTool : AiTool {
        override val name: String = "view_cabinet_image"
        override val description: String = "随机看图"
        override val actionClass: AiActionClass = AiActionClass.READ_CONTENT
        override val parameters: String = "{}"

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope = ToolEnvelope.Ok(name, textPayload("ok"))
    }

    @Test
    fun sameResolvedEntitySharesGrantKeyAndUnknownOrConflictingPathGetsNull() =
        runBlocking {
            val repo = repositoryOf(listOf(entity("texts/a.txt", "alias-a.txt"), entity("texts/b.txt", "alias-b.txt")))
            val readTool = CabinetReadFileTool(context, repo)
            val summaryTool = BookSummaryTool(context, repo)

            for (tool in listOf(readTool, summaryTool)) {
                val first = sessionGrantKey(tool, call("1", tool.name, """{"path":"texts/a.txt"}"""))
                val second = sessionGrantKey(tool, call("2", tool.name, """{"path":"  texts/a.txt  "}"""))
                assertEquals("已解析的同一实体两次调用免审键必须相同", "${tool.name}|texts/a.txt", first)
                assertEquals(first, second)

                val otherEntity = sessionGrantKey(tool, call("3", tool.name, """{"path":"texts/b.txt"}"""))
                assertEquals("${tool.name}|texts/b.txt", otherEntity)
                assertFalse(first == otherEntity)

                assertNull("path 指向库外未收录路径时不能退回工具名", sessionGrantKey(tool, call("4", tool.name, """{"path":"texts/unknown.txt"}""")))
                assertNull("path 填显示名（非库内相对路径）不能免审", sessionGrantKey(tool, call("5", tool.name, """{"path":"alias-a"}""")))
                assertNull("夹带冲突 name 时免审键必须为 null", sessionGrantKey(tool, call("6", tool.name, """{"path":"texts/a.txt","name":"texts/b.txt"}""")))
                assertNull("夹带冲突 relativePath 时免审键必须为 null", sessionGrantKey(tool, call("7", tool.name, """{"path":"texts/a.txt","relativePath":"texts/b.txt"}""")))
                assertNull("只传 name 不传 path 时免审键必须为 null", sessionGrantKey(tool, call("8", tool.name, """{"name":"texts/a.txt"}""")))
                assertNull("非法 JSON 参数免审键必须为 null", sessionGrantKey(tool, call("9", tool.name, "{broken")))
                assertNull("非对象 JSON 参数免审键必须为 null", sessionGrantKey(tool, call("10", tool.name, "[1,2]")))
            }
        }

    @Test
    fun perToolScopeKeepsToolNameAsGrantKey() =
        runBlocking {
            val tool = PerToolContentTool()
            assertEquals(tool.name, sessionGrantKey(tool, call("1", tool.name, """{"path":"texts/a.txt"}""")))
            assertEquals(tool.name, sessionGrantKey(tool, call("2", tool.name, "{bad json")))
        }

    @Test
    fun readFileExecuteRequiresCanonicalPathWithoutAliases() =
        runBlocking {
            writeVaultText("texts/a.txt", "正文内容：alpha beta gamma")
            val tool = CabinetReadFileTool(context, repositoryOf(listOf(entity("texts/a.txt", "alias-a.txt"))))

            val byNameOnly = tool.execute(mapOf("name" to JsonPrimitive("texts/a.txt")))
            assertTrue("只传 name 不给 path 必须返回 Error，实际：$byNameOnly", byNameOnly is ToolEnvelope.Error)
            val byRelativePathAliasOnly = tool.execute(mapOf("relativePath" to JsonPrimitive("texts/a.txt")))
            assertTrue("只传 relativePath 别名不给 path 必须返回 Error", byRelativePathAliasOnly is ToolEnvelope.Error)
            val conflicting = tool.execute(mapOf("path" to JsonPrimitive("texts/a.txt"), "name" to JsonPrimitive("texts/b.txt")))
            assertTrue("path 与 name 冲突必须返回 Error", conflicting is ToolEnvelope.Error)

            val ok = tool.execute(mapOf("path" to JsonPrimitive("texts/a.txt")))
            assertTrue("正常库内相对路径必须能读出正文，实际：$ok", ok is ToolEnvelope.Ok)
        }

    private suspend fun waitForPending(approvals: ChatApprovalCoordinator): ChatService.ApprovalRequest =
        withTimeout(5_000) {
            while (approvals.pendingApproval.value == null) {
                delay(10)
            }
            approvals.pendingApproval.value!!
        }

    private fun runnerFor(
        tool: AiTool,
        grants: SessionGrants,
        approvals: ChatApprovalCoordinator,
    ): ChatToolRunner {
        val registry = AiToolRegistry()
        registry.register(
            object : CapabilityPack {
                override val id: String = "s04_test"
                override val tools: List<AiTool> = listOf(tool)
            },
        )
        return ChatToolRunner(registry, grants, approvals, SessionOutboundGuard())
    }

    @Test
    fun chatToolRunnerBindsSessionGrantToResolvedEntity() =
        runBlocking {
            writeVaultText("texts/a.txt", "AAA body of a")
            writeVaultText("texts/b.txt", "BBB body of b")
            val tool = CabinetReadFileTool(context, repositoryOf(listOf(entity("texts/a.txt"), entity("texts/b.txt"))))
            val grants = SessionGrants()
            val approvals = ChatApprovalCoordinator(grants)
            val runner = runnerFor(tool, grants, approvals)
            val gate = PolicyGate(AgentPolicy(read = AgentPolicy.Access.Ask))

            // 1. 首次读 a.txt 需要审批；用户勾选本会话不再询问后执行成功
            val firstJob = async { runner.runTool("s1", call("c1", tool.name, """{"path":"texts/a.txt"}"""), gate) }
            val firstReq = waitForPending(approvals)
            assertTrue(firstReq.canRemember)
            assertEquals("read_cabinet_file|texts/a.txt", firstReq.grantKey)
            approvals.respond(approved = true, rememberForSession = true, sessionId = "s1")
            val firstResult = withTimeout(5_000) { firstJob.await() }
            assertTrue("批准后应返回正文，实际：$firstResult", firstResult is ToolEnvelope.Ok)
            assertNull(approvals.pendingApproval.value)

            // 2. 同文件再次调用直接免审执行，不再弹卡
            val cached = withTimeout(5_000) { runner.runTool("s1", call("c2", tool.name, """{"path":"texts/a.txt"}"""), gate) }
            assertTrue("同文件第二次读取应免审返回 Ok，实际：$cached", cached is ToolEnvelope.Ok)
            assertNull("免审命中时不应出现待批卡", approvals.pendingApproval.value)

            // 3. 换到 b.txt 不能复用 a.txt 的免审；拒绝后不执行
            val otherJob = async { runner.runTool("s1", call("c3", tool.name, """{"path":"texts/b.txt"}"""), gate) }
            val otherReq = waitForPending(approvals)
            assertEquals("read_cabinet_file|texts/b.txt", otherReq.grantKey)
            approvals.respond(approved = false, rememberForSession = false, sessionId = "s1")
            assertTrue("b.txt 未批准不能静默执行", withTimeout(5_000) { otherJob.await() } is ToolEnvelope.Denied)

            // 4. 夹带冲突 name 不能复用 a.txt 的免审键，也不能通过 remember 写入宽泛键
            val smuggleJob =
                async {
                    runner.runTool("s1", call("c4", tool.name, """{"path":"texts/a.txt","name":"texts/b.txt"}"""), gate)
                }
            val smuggleReq = waitForPending(approvals)
            assertFalse("参数冲突无法定位实体时审批卡不可记住本会话授权", smuggleReq.canRemember)
            approvals.respond(approved = true, rememberForSession = true, sessionId = "s1")
            assertTrue("本次明确批准后仍按原参数执行并拒绝冲突参数", withTimeout(5_000) { smuggleJob.await() } is ToolEnvelope.Error)
            assertFalse("绝不能把冲突调用记成整个工具免审", grants.isGranted("s1", tool.name))

            // 5. 验证 remember 没偷偷写入空键：只传 name 的调用仍需弹审批卡
            val nameOnlyJob = async { runner.runTool("s1", call("c5", tool.name, """{"name":"texts/a.txt"}"""), gate) }
            assertNotNull(waitForPending(approvals))
            approvals.respond(approved = false, rememberForSession = false, sessionId = "s1")
            assertTrue(withTimeout(5_000) { nameOnlyJob.await() } is ToolEnvelope.Denied)
        }
}
