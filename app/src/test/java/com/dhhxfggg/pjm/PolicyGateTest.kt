package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.PolicyGate
import com.dhhxfggg.pjm.domain.ai.textPayload
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 代理策略闸门的契约测试。
 *
 * 工具目录是**开放的** —— 只要有人写一个 [AiTool] 并注册进去，模型就能提议调用它。
 * 真正决定「这次能不能做」的是闸门，所以闸门的裁决必须被测试钉死。
 *
 * 这里的语义是：**开关即授权**。设置页某档开关打开 → 该类操作静默执行；
 * 关掉 → 拒绝并把理由回给模型。没有二次确认弹卡。
 */
class PolicyGateTest {
    private class FakeTool(
        override val name: String,
        override val actionClass: AiActionClass,
        override val description: String = "测试工具",
    ) : AiTool {
        override val parameters: String = "{}"

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope = ToolEnvelope.Ok(toolName = name, payload = textPayload("ok"))
    }

    @Test
    fun allOpenCategories_areSilentlyAllowed() {
        val gate = PolicyGate(AgentPolicy())
        listOf(
            AiActionClass.READ_META,
            AiActionClass.READ_CONTENT,
            AiActionClass.WRITE_CONTENT,
            AiActionClass.DELETE,
            AiActionClass.SETTINGS,
            AiActionClass.SYSTEM,
            AiActionClass.SEARCH,
        ).forEach { actionClass ->
            assertTrue("$actionClass 开关打开应静默放行", gate.decide(FakeTool("x", actionClass)) is PolicyGate.Decision.Allowed)
        }
    }

    @Test
    fun readOff_rejectsBothMetaAndContent() {
        val gate = PolicyGate(AgentPolicy(allowRead = false))
        assertTrue(gate.decide(FakeTool("list", AiActionClass.READ_META)) is PolicyGate.Decision.Rejected)
        assertTrue(gate.decide(FakeTool("read", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.Rejected)
    }

    @Test
    fun modifyAndDelete_areIndependentSwitches() {
        val modifyOff = PolicyGate(AgentPolicy(allowModify = false))
        assertTrue(modifyOff.decide(FakeTool("x", AiActionClass.SETTINGS)) is PolicyGate.Decision.Rejected)
        assertTrue(modifyOff.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.Rejected)
        // 关掉「改」不该影响「删」—— 删是另一档
        assertTrue(modifyOff.decide(FakeTool("x", AiActionClass.DELETE)) is PolicyGate.Decision.Allowed)

        val deleteOff = PolicyGate(AgentPolicy(allowDelete = false))
        assertTrue(deleteOff.decide(FakeTool("x", AiActionClass.DELETE)) is PolicyGate.Decision.Rejected)
        assertTrue(deleteOff.decide(FakeTool("x", AiActionClass.SYSTEM)) is PolicyGate.Decision.Rejected)
        // 关掉「删」不该影响「改」
        assertTrue(deleteOff.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.Allowed)
    }

    @Test
    fun searchOff_rejectsSearch() {
        val gate = PolicyGate(AgentPolicy(allowSearch = false))
        assertTrue(gate.decide(FakeTool("web", AiActionClass.SEARCH)) is PolicyGate.Decision.Rejected)
    }

    @Test
    fun sendOut_isAlwaysRejected() {
        // 外发不挂开关：它需要每次明示目标主机，全部开关打开也必须仍然被拒。
        val everythingOn = AgentPolicy(allowRead = true, allowModify = true, allowDelete = true, allowSearch = true)
        val gate = PolicyGate(everythingOn)
        val decision = gate.decide(FakeTool("send_mail", AiActionClass.SEND_OUT))
        assertTrue(decision is PolicyGate.Decision.Rejected)
        assertTrue((decision as PolicyGate.Decision.Rejected).reason.isNotBlank())
    }

    @Test
    fun rejectionReason_isNotEmpty() {
        val gate = PolicyGate(AgentPolicy(allowDelete = false))
        val decision = gate.decide(FakeTool("delete_file", AiActionClass.DELETE))
        assertTrue(decision is PolicyGate.Decision.Rejected)
        assertTrue((decision as PolicyGate.Decision.Rejected).reason.isNotBlank())
    }

    @Test
    fun policyDefaults_matchTheProductDecision() {
        val policy = AgentPolicy()
        assertTrue(policy.allowRead)
        assertTrue(policy.allowModify)
        assertTrue(policy.allowDelete)
        assertTrue(policy.allowSearch)
        assertFalse(policy.allows(AiActionClass.SEND_OUT))
    }

    @Test
    fun allows_mapsActionClassesToSwitches() {
        val policy = AgentPolicy(allowRead = true, allowModify = false, allowDelete = false, allowSearch = false)
        assertTrue(policy.allows(AiActionClass.READ_META))
        assertTrue(policy.allows(AiActionClass.READ_CONTENT))
        assertTrue(!policy.allows(AiActionClass.DELETE))
        assertTrue(!policy.allows(AiActionClass.SETTINGS))
        assertTrue(!policy.allows(AiActionClass.SEARCH))
        assertTrue(!policy.allows(AiActionClass.SEND_OUT))
    }

    @Test
    fun toolArgumentsAreNotEvaluatedBeforeTheGate() {
        // 闸门裁决的是**工具**，不是参数 —— 参数在放行之后才解析。
        val exploding =
            object : AiTool {
                override val name: String = "boom"
                override val description: String = ""
                override val actionClass: AiActionClass = AiActionClass.DELETE
                override val parameters: String = "{}"

                override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope = throw IllegalStateException("不该被执行")
            }
        val gate = PolicyGate(AgentPolicy(allowDelete = false))
        assertTrue(gate.decide(exploding) is PolicyGate.Decision.Rejected)
        val arg: JsonElement = JsonPrimitive("x")
        assertEquals("x", (arg as JsonPrimitive).content)
    }
}
