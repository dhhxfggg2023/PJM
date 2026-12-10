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
 * ### 三档语义
 * - [PolicyGate.Decision.Allowed]：静默执行
 * - [PolicyGate.Decision.NeedsApproval]：执行前问一次
 * - [PolicyGate.Decision.Rejected]：拒绝
 *
 * 四个「允许」开关是**上限**：关掉 = 那条路不存在。
 * 「要不要问一次」是另一组档位，默认按「最坏后果」分配：
 * 读静默，改/删/联网问一次。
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
    fun defaultPolicy_asksBeforeRiskyActionsAndStaysSilentForReads() {
        // 默认档位：读静默（不然这项能力没法用），改/删/联网问一次。
        val gate = PolicyGate(AgentPolicy())
        assertTrue(
            "读元数据默认应静默放行",
            gate.decide(FakeTool("x", AiActionClass.READ_META)) is PolicyGate.Decision.Allowed,
        )
        assertTrue(
            "读内容默认应静默放行",
            gate.decide(FakeTool("x", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.Allowed,
        )
        listOf(
            AiActionClass.WRITE_CONTENT,
            AiActionClass.SETTINGS,
            AiActionClass.DELETE,
            AiActionClass.SYSTEM,
            AiActionClass.SEARCH,
        ).forEach { actionClass ->
            assertTrue(
                "$actionClass 默认应先问一次",
                gate.decide(FakeTool("x", actionClass)) is PolicyGate.Decision.NeedsApproval,
            )
        }
    }

    @Test
    fun deleteAlwaysNeedsApproval_evenWhenAskFlagIsOff() {
        // 删除不可逆：永远逐次确认，不参与「本会话内允许」那类批量授权。
        val gate = PolicyGate(AgentPolicy(askBeforeDelete = false))
        assertTrue(
            "删除永远要先问一次",
            gate.decide(FakeTool("x", AiActionClass.DELETE)) is PolicyGate.Decision.NeedsApproval,
        )
    }

    @Test
    fun askFlagsCanTurnRiskyActionsIntoSilentExecution() {
        val gate = PolicyGate(AgentPolicy(askBeforeModify = false, askBeforeSearch = false))
        assertTrue(
            "关掉「改动前问」后应静默执行",
            gate.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.Allowed,
        )
        assertTrue(
            "关掉「联网前问」后应静默执行",
            gate.decide(FakeTool("x", AiActionClass.SEARCH)) is PolicyGate.Decision.Allowed,
        )
    }

    @Test
    fun askFlagCanTurnReadsIntoApproval() {
        val gate = PolicyGate(AgentPolicy(askBeforeRead = true))
        assertTrue(
            "打开「读取前问」后读内容要先问",
            gate.decide(FakeTool("x", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.NeedsApproval,
        )
    }

    @Test
    fun rejectionTakesPriorityOverApproval() {
        // 开关关掉时，不管「问一次」的标志如何，一律拒绝 ——
        // 「允许」是上限，不是「必须允许」。
        val gate = PolicyGate(AgentPolicy(allowModify = false, askBeforeModify = false))
        assertTrue(
            "关掉开关后必须拒绝，不能因为「不问」就放行",
            gate.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.Rejected,
        )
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
        assertTrue(modifyOff.decide(FakeTool("x", AiActionClass.DELETE)) is PolicyGate.Decision.NeedsApproval)

        val deleteOff = PolicyGate(AgentPolicy(allowDelete = false))
        assertTrue(deleteOff.decide(FakeTool("x", AiActionClass.DELETE)) is PolicyGate.Decision.Rejected)
        assertTrue(deleteOff.decide(FakeTool("x", AiActionClass.SYSTEM)) is PolicyGate.Decision.Rejected)
        // 关掉「删」不该影响「改」
        assertTrue(deleteOff.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.NeedsApproval)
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
    fun approvalRequest_carriesTheToolAndAnExplanation() {
        // 提议卡要显示「要做什么」与「为什么需要确认」，两样都不能空。
        val gate = PolicyGate(AgentPolicy())
        val decision = gate.decide(FakeTool("delete_file", AiActionClass.DELETE))
        assertTrue(decision is PolicyGate.Decision.NeedsApproval)
        val approval = decision as PolicyGate.Decision.NeedsApproval
        assertEquals("delete_file", approval.tool.name)
        assertTrue("批准理由不能为空", approval.reason.isNotBlank())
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
