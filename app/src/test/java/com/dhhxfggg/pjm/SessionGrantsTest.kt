package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ChatApprovalCoordinator
import com.dhhxfggg.pjm.domain.ai.SessionGrants
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「本次会话内不再询问」的授权边界。
 *
 * 原来的实现是一份**进程级**的工具名集合：在 A 会话点「本次允许」之后，
 * 切到 B 会话做同类操作也不再询问。这条测试钉住文案承诺的语义：
 * 授权只属于它被授予的那个会话。
 */
class SessionGrantsTest {
    @Test
    fun grantInOneSessionDoesNotLeakToAnother() {
        val grants = SessionGrants()
        grants.grant("session-a", "rename_file")

        assertTrue(grants.isGranted("session-a", "rename_file"))
        assertFalse("另一个会话不能复用这次授权", grants.isGranted("session-b", "rename_file"))
        assertFalse("同一会话里的别的工具不受影响", grants.isGranted("session-a", "other_tool"))
    }

    @Test
    fun forgetDropsOnlyThatSession() {
        val grants = SessionGrants()
        grants.grant("session-a", "rename_file")
        grants.grant("session-b", "rename_file")

        grants.forget("session-a")

        assertFalse(grants.isGranted("session-a", "rename_file"))
        assertTrue("删 A 会话不该动 B 会话的授权", grants.isGranted("session-b", "rename_file"))
    }

    @Test
    fun clearDropsEverything() {
        val grants = SessionGrants()
        grants.grant("session-a", "rename_file")
        grants.grant("session-b", "rename_file")

        grants.clear()

        assertFalse(grants.isGranted("session-a", "rename_file"))
        assertFalse(grants.isGranted("session-b", "rename_file"))
    }

    private class FakeTool(
        override val name: String,
        override val actionClass: AiActionClass,
    ) : AiTool {
        override val description: String = "测试工具"
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope = ToolEnvelope.Ok(name, textPayload("ok"))
    }

    /**
     * 「本会话内不再询问」只对只读/检索生效。
     *
     * 旧实现只排除 DELETE，写一次文件后勾「不再询问」会让同会话的任意写入
     * 都静默执行；审批卡也不该给这个选项。
     */
    @Test
    fun writeApprovalCannotBeRemembered() =
        runBlocking {
            val grants = SessionGrants()
            val coordinator = ChatApprovalCoordinator(grants)
            val tool = FakeTool("write_cabinet_file", AiActionClass.WRITE_CONTENT)
            val job = async { coordinator.await("s1", tool, AiToolCall("c1", tool.name, "{}")) }

            var waited = 0
            while (coordinator.pendingApproval.value == null && waited < 200) {
                delay(1)
                waited++
            }
            assertFalse("写入类不该显示「本会话不再询问」", coordinator.pendingApproval.value!!.canRemember)

            coordinator.respond(approved = true, rememberForSession = true, sessionId = "s1")
            assertTrue(job.await())
            assertFalse("写入类的「不再询问」不能落进授权表", grants.isGranted("s1", tool.name))
        }

    @Test
    fun readApprovalCanBeRemembered() =
        runBlocking {
            val grants = SessionGrants()
            val coordinator = ChatApprovalCoordinator(grants)
            val tool = FakeTool("read_cabinet_file", AiActionClass.READ_CONTENT)
            val call = AiToolCall("c1", tool.name, """{"path":"a.txt"}""")
            val job = async { coordinator.await("s1", tool, call) }

            var waited = 0
            while (coordinator.pendingApproval.value == null && waited < 200) {
                delay(1)
                waited++
            }
            assertTrue("只读类可以记住", coordinator.pendingApproval.value!!.canRemember)

            coordinator.respond(approved = true, rememberForSession = true, sessionId = "s1")
            assertTrue(job.await())
            assertTrue("同一文件的重复读取可以记住", grants.isGranted("s1", "read_cabinet_file|a.txt"))
            assertFalse("批准读 a.txt 不该顺带允许静默读 b.txt", grants.isGranted("s1", "read_cabinet_file|b.txt"))
        }

    /**
     * 停用一个能力必须同时撤销它已有的授权。
     *
     * 「停用 → 重新启用」是用户最容易被误导的一步：重新启用看起来是回到默认，
     * 若旧授权还留着，第一次执行就静默跑掉，用户根本没再确认过。
     * 这里钉住 [SessionGrants.revokeTool] 的语义。
     */
    @Test
    fun revokeToolClearsGrantsAcrossAllSessions() {
        val grants = SessionGrants()
        grants.grant("s1", "read_cabinet_file|a.txt")
        grants.grant("s1", "read_cabinet_file|b.txt")
        grants.grant("s2", "read_cabinet_file|c.txt")
        grants.grant("s1", "web_search")

        grants.revokeTool("read_cabinet_file")

        listOf("s1" to "read_cabinet_file|a.txt", "s1" to "read_cabinet_file|b.txt", "s2" to "read_cabinet_file|c.txt").forEach { (s, k) ->
            assertFalse("撤销后不该还留着：$s/$k", grants.isGranted(s, k))
        }
        assertTrue("别的工具不该被误伤", grants.isGranted("s1", "web_search"))
    }

    /** 前缀相同的另一个工具名不能被误伤（read_file vs read_file_v2）。 */
    @Test
    fun revokeToolDoesNotHitSimilarNames() {
        val grants = SessionGrants()
        grants.grant("s1", "read_file_v2")
        grants.revokeTool("read_file")
        assertTrue("同名前缀的另一个工具不该被撤销", grants.isGranted("s1", "read_file_v2"))
    }
}
