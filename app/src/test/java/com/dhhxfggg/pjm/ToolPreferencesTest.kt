package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.PolicyGate
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.CapabilityPack
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 逐个能力的开关：存得住、**真的拦得住**、清单里带得回归属。
 *
 * 中间那一条最要紧：设置页关掉一个开关，如果只是「不再推荐给模型」，
 * 用户看到的是开关关着、行为却没变 —— 这是最坏的一种状态，
 * 因为用户已经据此认为自己收紧了权限。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ToolPreferencesTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    private class FakeTool(
        override val name: String,
        override val actionClass: AiActionClass,
    ) : AiTool {
        override val description: String = "测试用"
        override val parameters: String = """{"type":"object","properties":{}}"""

        override suspend fun execute(args: Map<String, kotlinx.serialization.json.JsonElement>): ToolEnvelope = ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
    }

    private fun everythingOn(): AgentPolicy =
        AgentPolicy(
            read = AgentPolicy.Access.Allow,
            modify = AgentPolicy.Access.Allow,
            search = AgentPolicy.Access.Allow,
        )

    @Test
    fun disabledNamesPersistAndCanBeCleared() =
        runBlocking {
            val store = ToolPreferencesStore(context)
            assertTrue(store.loadDisabled().isEmpty())

            store.setEnabled("rename_cabinet_file", false)
            store.setEnabled("delete_cabinet_file", false)
            assertEquals(setOf("rename_cabinet_file", "delete_cabinet_file"), store.loadDisabled())

            // 重新启用只拿走一个
            store.setEnabled("rename_cabinet_file", true)
            assertEquals(setOf("delete_cabinet_file"), store.loadDisabled())

            store.enableAll()
            assertTrue(store.loadDisabled().isEmpty())
        }

    @Test
    fun disabledToolIsRejectedEvenWhenTheClassIsAllowed() {
        // 类别是「允许」，但用户单独关掉了它 —— 必须拒绝，且理由说清怎么恢复
        val gate = PolicyGate(everythingOn(), disabled = setOf("download_url"))
        val decision = gate.decide(FakeTool("download_url", AiActionClass.DOWNLOAD))
        assertTrue(decision is PolicyGate.Decision.Rejected)
        val reason = (decision as PolicyGate.Decision.Rejected).reason
        assertEquals(PolicyGate.DISABLED_REASON, reason)
        assertTrue("拒绝理由要给出恢复路径", reason.contains("工具清单"))
    }

    @Test
    fun disabledToolIsRejectedBeforeAsking() {
        // 停用优先于「每次询问」：既然用户已经表达过「不要它」，
        // 再弹一张确认卡只会让他重复点一次拒绝
        val gate = PolicyGate(AgentPolicy(read = AgentPolicy.Access.Ask), disabled = setOf("read_cabinet_file"))
        assertTrue(gate.decide(FakeTool("read_cabinet_file", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.Rejected)
    }

    @Test
    fun enablingKeepsTheClassVerdictUntouched() {
        // 停用名单是**额外的**一层：解除停用后回到该类别原本的裁决，
        // 不能把类别也一起改掉
        val allowed = PolicyGate(everythingOn(), disabled = emptySet())
        assertTrue(allowed.decide(FakeTool("read_cabinet_file", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.Allowed)
        val denied = PolicyGate(AgentPolicy(read = AgentPolicy.Access.Deny), disabled = emptySet())
        assertTrue(denied.decide(FakeTool("read_cabinet_file", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.Rejected)
    }

    @Test
    fun registryEntriesCarryTheirPack() {
        val registry = AiToolRegistry()
        registry.register(
            object : CapabilityPack {
                override val id: String = "alpha"
                override val tools: List<AiTool> = listOf(FakeTool("a_one", AiActionClass.READ_META))
            },
        )
        registry.register(
            object : CapabilityPack {
                override val id: String = "beta"
                override val tools: List<AiTool> = listOf(FakeTool("b_one", AiActionClass.READ_META))
            },
        )
        val entries = registry.entries()
        assertEquals(2, entries.size)
        assertEquals("alpha", entries.first { it.tool.name == "a_one" }.packId)
        assertEquals("beta", entries.first { it.tool.name == "b_one" }.packId)
    }
}
