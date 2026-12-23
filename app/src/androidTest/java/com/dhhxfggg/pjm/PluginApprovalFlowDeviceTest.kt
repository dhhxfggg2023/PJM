package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.RemoteAiProvider
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginStore
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真实审批链路：**模型提议 → 闸门裁决 → 停下等应答 → 用户点「允许」→ 工具执行**。
 *
 * ### 为什么这条不能只靠工具层测试
 * 之前所有插件测试都是直接调 `InstallPluginTool.execute(...)`，等于把「用户同意」
 * 这一步删掉之后测「装上了没有」。而那一步恰好是整条设计里唯一的安全检查点：
 * install_plugin 归 SYSTEM 档，它必须**停下来等**一个真人点按钮，
 * 而不是走完闸门自己就执行了。
 *
 * 只要有一条路径让它在无人应答时继续往下跑，插件就在用户不知情时装上了，
 * 而工具层的测试永远是绿的 —— 因为它根本不经过那一层。
 *
 * ### 这里用真实的 ChatService + 真实的注册表
 * 唯一替换的是模型（[ScriptedProvider]）：它只会照着脚本吐工具提议，
 * 这样「模型说要装」与「用户同不同意」就被分开成两件可以分别断言的事。
 */
@RunWith(AndroidJUnit4::class)
class PluginApprovalFlowDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val entry: MainApplication.MainAppEntryPoint =
        EntryPointAccessors.fromApplication(context, MainApplication.MainAppEntryPoint::class.java)

    private val chat: ChatService get() = entry.chatService()

    private val scripted = ScriptedProvider()

    @After
    fun cleanup() =
        runBlocking {
            entry.aiProviderRegistry().unregister(scripted)
            // 恢复真实路由来源：测试期间临时把路由指向假档案，不清掉会让后续用例选不到真实提供方
            entry.aiProviderRegistry().bindProfileRoute { AiProviderStore(context).loadActive() }
            val store = SandboxPluginStore(context)
            store.installed().forEach { store.uninstall(it.id) }
            // 策略与停用名单是持久化的：不清掉，后面的用例会继承这次的改动
            entry.agentPolicyStore().save(AgentPolicy())
            entry.toolPreferencesStore().enableAll()
        }

    /**
     * 注册假提供方并把注册表的档案路由指向一份可用档案。
     *
     * 引入通用插件宿主后，注册表按当前活动档案路由（见 AiProviderRegistry.bindProfileRoute）：
     * 只 register 不配档案时，select() 会如实报告「尚未配置 AI 服务」，请求根本到不了工具闸门。
     */
    private fun registerScripted() {
        entry.aiProviderRegistry().register(scripted)
        entry.aiProviderRegistry().bindProfileRoute {
            AiProviderProfile(
                id = "approval-device-test-profile",
                name = "审批链路测试",
                presetId = "custom",
                baseUrl = "http://127.0.0.1",
                currentModelId = "scripted",
            )
        }
    }

    /** 让 SYSTEM 档走到「需要批准」而不是「拒绝」；读档不用开。 */
    private suspend fun allowSystemTier() {
        entry.agentPolicyStore().save(AgentPolicy(delete = AgentPolicy.Access.Ask))
    }

    /** 用结构化方式拼 manifest：手写字符串拼接在这里已经错过一次（转义不对） */
    private fun manifest(script: String): String =
        buildJsonObject {
            put("id", JsonPrimitive("net.example.approval"))
            put("name", JsonPrimitive("审批链路测试"))
            put("description", JsonPrimitive("验证真实审批"))
            put("allow_hosts", buildJsonArray { add(JsonPrimitive("api.example.com")) })
            put("credential_hosts", buildJsonArray { })
            put("script", JsonPrimitive(script))
        }.toString()

    /** 工具提议的参数：manifest 本身是**字符串**参数，所以要再编码一层 */
    private fun installArguments(script: String): String = buildJsonObject { put("manifest", JsonPrimitive(manifest(script))) }.toString()

    /**
     * 用户点「允许」之后，插件才装上。
     *
     * 断言的两半缺一不可：**提议被停住时还没装**，**点完之后才装**。
     * 只断言后一半的话，一个「不停下来直接装」的实现也会通过。
     */
    @Test
    fun pluginIsInstalledOnlyAfterTheUserApproves() {
        runBlocking {
            allowSystemTier()
            entry.capabilityBootstrap().install()
            registerScripted()
            scripted.calls =
                listOf(
                    AiToolCall(
                        id = "call-1",
                        name = "install_plugin",
                        arguments = """{"manifest":""" + JsonPrimitive(manifest("function run(i) { return 'approved'; }")) + "}",
                    ),
                )

            val session = chat.createSession("安装测试")
            val gate = chat.pendingApproval

            // 发送放在后台：它会停在「等待用户批准」那一步
            val job =
                CoroutineScope(Dispatchers.IO).launch {
                    chat.send(sessionId = session.id, text = "装一个插件")
                }

            // 等它真的停下来（这是本条的核心：它必须停下来）
            val request = awaitApproval(gate)
            checkNotNull(request) { "闸门没有停下来等用户批准 —— 插件会在无人应答时被装上" }

            assertNull(
                "还没批准就已经装上了：审批这一步被绕过了",
                SandboxPluginStore(context).find("net.example.approval"),
            )
            assertTrue("审批卡要摊开它能访问哪些主机", request.highlights.any { it.asString(context).contains("api.example.com") })
            assertEquals("安装属于系统级操作，不能被「本会话不再询问」记住", false, request.canRemember)

            // 用户点「允许」
            chat.respondToApproval(approved = true, sessionId = session.id)
            job.join()

            assertNotNull(
                "点了允许之后必须真的装上",
                SandboxPluginStore(context).find("net.example.approval"),
            )
        }
    }

    /** 用户点「拒绝」时，插件绝不能出现 —— 拒绝必须真的等于不执行。 */
    @Test
    fun rejectingTheApprovalInstallsNothing() {
        runBlocking {
            allowSystemTier()
            entry.capabilityBootstrap().install()
            registerScripted()
            scripted.calls =
                listOf(
                    AiToolCall(
                        id = "call-2",
                        name = "install_plugin",
                        arguments = """{"manifest":""" + JsonPrimitive(manifest("function run(i) { return 'no'; }")) + "}",
                    ),
                )

            val session = chat.createSession("拒绝测试")
            val gate = chat.pendingApproval
            val job =
                CoroutineScope(Dispatchers.IO).launch {
                    chat.send(sessionId = session.id, text = "装一个插件")
                }

            assertNotNull("应先停下来等批准", awaitApproval(gate))
            chat.respondToApproval(approved = false, sessionId = session.id)
            job.join()

            assertNull("用户拒绝了，插件不能出现", SandboxPluginStore(context).find("net.example.approval"))
        }
    }

    /**
     * 等一个待批请求出现。
     *
     * ✖ 不能用 idle / runBlocking 直接在测试线程上等：ChatService 的审批
     *   在 Dispatchers.IO 上阻塞，主线程去 idle 会两边互等。
     * ✔ 轮询 + 让出 CPU，与项目里其它异步断言一致。
     */
    private suspend fun awaitApproval(flow: StateFlow<ChatService.ApprovalRequest?>): ChatService.ApprovalRequest? {
        repeat(100) {
            flow.value?.let { return it }
            delay(50)
        }
        return null
    }

    /** 照着脚本吐工具提议的假模型：不联网、不推理，只负责「提议」。 */
    private class ScriptedProvider : AiProvider {
        var calls: List<AiToolCall> = emptyList()

        private var served = false

        // 必须用内置远端提供方的 id：注册表把非插件档案路由到 RemoteAiProvider.ID，
        // 自定义 id 的替身永远选不中（见 registerScripted）。
        override val id: String = RemoteAiProvider.ID

        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult = AiResult.Success(text = "", providerId = id)

        override suspend fun generateStreaming(
            request: AiRequest,
            onDelta: (String) -> Unit,
            toolsJson: String?,
        ): AiResult {
            // 第一轮给出工具提议；之后的轮次给一句最终回答，别让循环继续烧
            if (!served) {
                served = true
                return AiResult.Success(text = "", providerId = id, toolCalls = calls)
            }
            onDelta("完成")
            return AiResult.Success(text = "完成", providerId = id)
        }
    }
}
