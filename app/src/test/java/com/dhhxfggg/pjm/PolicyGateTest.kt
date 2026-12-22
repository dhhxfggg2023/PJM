package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy.Access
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
 * ### 默认值 = 每次询问
 * 这是产品规则：新装应用时四档全部 [Access.Ask]，AI 每次执行前都先弹审批卡，
 * 未经允许绝不静默执行；删除 / 系统操作永远不能被静默放行。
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
    fun defaultPolicy_asksEverythingExceptAlwaysDeniedSendOut() {
        // 默认每次询问：任何动作都要先弹审批卡等用户点允许，没有任何一类被静默放行。
        // 外发（SEND_OUT）是设计上的恒拒例外。
        val gate = PolicyGate(AgentPolicy())
        AiActionClass.entries.forEach { actionClass ->
            val decision = gate.decide(FakeTool("x", actionClass))
            if (actionClass == AiActionClass.SEND_OUT) {
                assertTrue("$actionClass 恒拒", decision is PolicyGate.Decision.Rejected)
            } else {
                assertTrue("$actionClass 默认必须先请求批准而不是静默执行", decision is PolicyGate.Decision.NeedsApproval)
            }
        }
    }

    @Test
    fun deleteNeverSilent_evenWhenStorageSaysAllow() {
        // 删除不可逆：存储里被写成「允许」（旧数据、手改配置）时，
        // 裁决这一层把它降级成「每次询问」—— 不变量由裁决处兜住。
        val gate = PolicyGate(AgentPolicy(delete = Access.Allow))
        assertTrue(
            "删除永远不能静默执行",
            gate.decide(FakeTool("x", AiActionClass.DELETE)) is PolicyGate.Decision.NeedsApproval,
        )
        assertTrue(
            "系统操作同样不可静默",
            gate.decide(FakeTool("x", AiActionClass.SYSTEM)) is PolicyGate.Decision.NeedsApproval,
        )
    }

    @Test
    fun askLevel_producesApprovalRequests() {
        val gate = PolicyGate(AgentPolicy(modify = Access.Ask, search = Access.Ask))
        assertTrue(gate.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.NeedsApproval)
        assertTrue(gate.decide(FakeTool("x", AiActionClass.SETTINGS)) is PolicyGate.Decision.NeedsApproval)
        assertTrue(gate.decide(FakeTool("x", AiActionClass.SEARCH)) is PolicyGate.Decision.NeedsApproval)
    }

    @Test
    fun allowLevel_executesSilently() {
        val gate = PolicyGate(AgentPolicy(read = Access.Allow, modify = Access.Allow, search = Access.Allow))
        assertTrue(gate.decide(FakeTool("x", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.Allowed)
        assertTrue(gate.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.Allowed)
        assertTrue(gate.decide(FakeTool("x", AiActionClass.SEARCH)) is PolicyGate.Decision.Allowed)
    }

    @Test
    fun denyBeatsAsk() {
        // 一档只有一个值，不存在「既拒绝又询问」；这里钉住「拒绝就是拒绝」。
        val gate = PolicyGate(AgentPolicy(modify = Access.Deny))
        assertTrue(gate.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.Rejected)
    }

    @Test
    fun readScope_coversMetaAndContent() {
        val allowed = PolicyGate(AgentPolicy(read = Access.Allow))
        assertTrue(allowed.decide(FakeTool("list", AiActionClass.READ_META)) is PolicyGate.Decision.Allowed)
        assertTrue(allowed.decide(FakeTool("read", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.Allowed)

        val denied = PolicyGate(AgentPolicy(read = Access.Deny))
        assertTrue(denied.decide(FakeTool("list", AiActionClass.READ_META)) is PolicyGate.Decision.Rejected)
        assertTrue(denied.decide(FakeTool("read", AiActionClass.READ_CONTENT)) is PolicyGate.Decision.Rejected)
    }

    @Test
    fun scopesAreIndependent() {
        // 打开「改」不该连带打开「删」，反之亦然。
        val modifyOnly = PolicyGate(AgentPolicy(read = Access.Deny, modify = Access.Allow, delete = Access.Deny, search = Access.Deny))
        assertTrue(modifyOnly.decide(FakeTool("x", AiActionClass.SETTINGS)) is PolicyGate.Decision.Allowed)
        assertTrue(modifyOnly.decide(FakeTool("x", AiActionClass.DELETE)) is PolicyGate.Decision.Rejected)

        val deleteOnly = PolicyGate(AgentPolicy(read = Access.Deny, modify = Access.Deny, delete = Access.Ask, search = Access.Deny))
        assertTrue(deleteOnly.decide(FakeTool("x", AiActionClass.DELETE)) is PolicyGate.Decision.NeedsApproval)
        assertTrue(deleteOnly.decide(FakeTool("x", AiActionClass.WRITE_CONTENT)) is PolicyGate.Decision.Rejected)
    }

    @Test
    fun sendOut_isAlwaysRejected() {
        // 外发不挂开关：它需要每次明示目标主机，全部档位打开也必须仍然被拒。
        val everythingOn =
            AgentPolicy(read = Access.Allow, modify = Access.Allow, delete = Access.Ask, search = Access.Allow)
        val decision = PolicyGate(everythingOn).decide(FakeTool("send_mail", AiActionClass.SEND_OUT))
        assertTrue(decision is PolicyGate.Decision.Rejected)
        assertTrue((decision as PolicyGate.Decision.Rejected).reason.isNotBlank())
    }

    @Test
    fun rejectionReason_isNotEmpty() {
        val decision = PolicyGate(AgentPolicy(delete = Access.Deny)).decide(FakeTool("delete_file", AiActionClass.DELETE))
        assertTrue(decision is PolicyGate.Decision.Rejected)
        assertTrue((decision as PolicyGate.Decision.Rejected).reason.isNotBlank())
    }

    @Test
    fun approvalRequest_carriesTheToolAndAnExplanation() {
        // 提议卡要显示「要做什么」与「为什么需要确认」，两样都不能空。
        val decision = PolicyGate(AgentPolicy(delete = Access.Ask)).decide(FakeTool("delete_file", AiActionClass.DELETE))
        assertTrue(decision is PolicyGate.Decision.NeedsApproval)
        val approval = decision as PolicyGate.Decision.NeedsApproval
        assertEquals("delete_file", approval.tool.name)
        assertTrue("批准理由不能为空", approval.reason.isNotBlank())
    }

    @Test
    fun policyDefaults_matchTheProductDecision() {
        // 「新用户默认每次询问」是产品规则：默认值必须真的写在数据层，而不是靠界面初始状态。
        val policy = AgentPolicy()
        assertEquals(Access.Ask, policy.read)
        assertEquals(Access.Ask, policy.modify)
        assertEquals(Access.Ask, policy.delete)
        assertEquals(Access.Ask, policy.search)
        assertFalse(policy.allows(AiActionClass.SEND_OUT))
    }

    @Test
    fun allows_mapsActionClassesToScopes() {
        val policy = AgentPolicy(read = Access.Allow, modify = Access.Deny, delete = Access.Deny, search = Access.Deny)
        assertTrue(policy.allows(AiActionClass.READ_META))
        assertTrue(policy.allows(AiActionClass.READ_CONTENT))
        assertFalse(policy.allows(AiActionClass.DELETE))
        assertFalse(policy.allows(AiActionClass.SETTINGS))
        assertFalse(policy.allows(AiActionClass.SEARCH))
        assertFalse(policy.allows(AiActionClass.SEND_OUT))
    }

    @Test
    fun downloadNeedsBothNetworkAndModify() {
        // 下载 = 联网 + 写库。两项里任一项没放开，下载就必须被拦住 ——
        // 否则「允许联网搜索」会顺带允许模型往库里塞任意文件，
        // 或者「允许改名」会顺带允许模型去抓任意地址。
        val searchOnly = AgentPolicy(read = Access.Allow, modify = Access.Deny, search = Access.Allow)
        assertEquals(Access.Deny, searchOnly.decisionFor(AiActionClass.DOWNLOAD))

        val modifyOnly = AgentPolicy(read = Access.Allow, modify = Access.Allow, search = Access.Deny)
        assertEquals(Access.Deny, modifyOnly.decisionFor(AiActionClass.DOWNLOAD))

        val both = AgentPolicy(modify = Access.Allow, search = Access.Allow)
        assertEquals(Access.Allow, both.decisionFor(AiActionClass.DOWNLOAD))

        // 任一项要问，就问一次
        val askModify = AgentPolicy(modify = Access.Ask, search = Access.Allow)
        assertEquals(Access.Ask, askModify.decisionFor(AiActionClass.DOWNLOAD))
        val askSearch = AgentPolicy(modify = Access.Allow, search = Access.Ask)
        assertEquals(Access.Ask, askSearch.decisionFor(AiActionClass.DOWNLOAD))

        // 默认（每次询问）同样走询问档，不会静默下载
        assertEquals(Access.Ask, AgentPolicy().decisionFor(AiActionClass.DOWNLOAD))
    }

    @Test
    fun accessParse_fallsBackToDeny() {
        // 落库字符串认不出来时必须按「拒绝」：失败方向只能是关，不能是开。
        assertEquals(Access.Allow, Access.parse("Allow"))
        assertEquals(Access.Ask, Access.parse("Ask"))
        assertEquals(Access.Deny, Access.parse("Deny"))
        assertEquals(Access.Deny, Access.parse("silent"))
        assertEquals(Access.Deny, Access.parse(null))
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
        assertTrue(PolicyGate(AgentPolicy(delete = Access.Deny)).decide(exploding) is PolicyGate.Decision.Rejected)
        val arg: JsonElement = JsonPrimitive("x")
        assertEquals("x", (arg as JsonPrimitive).content)
    }
}
