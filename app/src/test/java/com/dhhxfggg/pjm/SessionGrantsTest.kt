package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ChatApprovalCoordinator
import com.dhhxfggg.pjm.domain.ai.SessionGrants
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetReadFileTool
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * 「本次会话内不再询问」的授权边界。
 *
 * 原来的实现是一份**进程级**的工具名集合：在 A 会话点「本次允许」之后，
 * 切到 B 会话做同类操作也不再询问。这条测试钉住文案承诺的语义：
 * 授权只属于它被授予的那个会话。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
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

    private fun fileEntity(relativePath: String): FileEntity =
        FileEntity(
            relativePath = relativePath,
            name = relativePath.substringAfterLast('/'),
            size = 8L,
            category = "texts",
            lastModified = 1_700_000_000_000L,
            isImage = false,
            extension = "txt",
            contentHash = null,
        )

    private fun repoWith(vararg entities: FileEntity): FileRepository {
        val files = entities.toList()
        return Proxy.newProxyInstance(
            FileRepository::class.java.classLoader,
            arrayOf(FileRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getFileByPath" -> files.firstOrNull { it.relativePath == args?.get(0) }
                "getFileByName" -> files.firstOrNull { it.name == args?.get(0) }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as FileRepository
    }

    @Test
    fun readApprovalCanBeRemembered() =
        runBlocking {
            val grants = SessionGrants()
            val coordinator = ChatApprovalCoordinator(grants)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val tool = CabinetReadFileTool(context, repoWith(fileEntity("a.txt")))
            val call = AiToolCall("c1", tool.name, """{"path":"a.txt"}""")
            val job = async { coordinator.await("s1", tool, call) }

            var waited = 0
            while (coordinator.pendingApproval.value == null && waited < 200) {
                delay(1)
                waited++
            }
            assertTrue("按文件绑定的只读类在解析成功时可以记住", coordinator.pendingApproval.value!!.canRemember)

            coordinator.respond(approved = true, rememberForSession = true, sessionId = "s1")
            assertTrue(job.await())
            assertTrue("同一文件的重复读取可以记住", grants.isGranted("s1", "read_cabinet_file|a.txt"))
            assertFalse("批准读 a.txt 不该顺带允许静默读 b.txt", grants.isGranted("s1", "read_cabinet_file|b.txt"))
            assertFalse("免审键不能放宽成整个工具名", grants.isGranted("s1", "read_cabinet_file"))
        }

    @Test
    fun unresolvableFilePathCannotBeRemembered() =
        runBlocking {
            val grants = SessionGrants()
            val coordinator = ChatApprovalCoordinator(grants)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val tool = CabinetReadFileTool(context, repoWith(fileEntity("a.txt")))
            val job = async { coordinator.await("s1", tool, AiToolCall("c9", tool.name, """{"path":"missing.txt"}""")) }

            var waited = 0
            while (coordinator.pendingApproval.value == null && waited < 200) {
                delay(1)
                waited++
            }
            val request = coordinator.pendingApproval.value!!
            assertFalse("无法解析出库内实体时审批卡不能提供本会话免审", request.canRemember)
            assertEquals("", request.grantKey)

            coordinator.respond(approved = true, rememberForSession = true, sessionId = "s1")
            assertTrue(job.await())
            assertFalse("不可免审的批准即使点了 remember 也不能写入空键或工具名", grants.isGranted("s1", ""))
            assertFalse(grants.isGranted("s1", tool.name))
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

    /** 停用后又启用（代数增加但 disabled 名单恢复为空）也必须让旧授权失效。 */
    @Test
    fun policyEpochAdvanceInvalidatesOldGrantsEvenAfterReEnable() {
        val grants = SessionGrants()
        grants.syncPolicyEpoch(0L)
        grants.grant("s1", "web_search")
        assertTrue(grants.isGranted("s1", "web_search"))

        // 对应 ToolPreferencesStore：停用时代数 +1，重新启用不再改代数。
        grants.syncPolicyEpoch(1L)

        assertFalse("停用再启用后旧会话授权必须作废", grants.isGranted("s1", "web_search"))
    }

    /** 代数不变时，正常的「本会话不再询问」授权必须保留。 */
    @Test
    fun unchangedPolicyEpochKeepsSessionGrants() {
        val grants = SessionGrants()
        grants.syncPolicyEpoch(3L)
        grants.grant("s1", "read_cabinet_file|a.txt")
        grants.syncPolicyEpoch(3L)
        assertTrue(grants.isGranted("s1", "read_cabinet_file|a.txt"))
    }

    /** 真实存储写入路径：停用再启用后代数必须前进，旧授权不能再恢复。 */
    @Test
    fun disablingToolThroughStoreAdvancesEpochEvenAfterReEnable() =
        kotlinx.coroutines.runBlocking {
            val context =
                ApplicationProvider.getApplicationContext<Context>()
            val store = ToolPreferencesStore(context)
            val before = store.loadPolicyEpoch()
            store.setEnabled("web_search", enabled = false)
            val afterDisable = store.loadPolicyEpoch()
            store.setEnabled("web_search", enabled = true)
            val afterEnable = store.loadPolicyEpoch()
            assertEquals("停用必须让代数前进", before + 1, afterDisable)
            assertEquals("重新启用不得回退代数", afterDisable, afterEnable)
            val grants = SessionGrants()
            grants.syncPolicyEpoch(before)
            grants.grant("s1", "web_search")
            grants.syncPolicyEpoch(afterEnable)
            assertFalse("经由真实开关停用后再启用，旧授权必须失效", grants.isGranted("s1", "web_search"))
        }
}
