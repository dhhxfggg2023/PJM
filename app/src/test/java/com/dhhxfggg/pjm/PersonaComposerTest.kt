package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.PersonaComposer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 人格拼装进 system prompt 的契约测试。
 *
 * ### 从「两栏」改成一栏之后
 * 曾经分成「说话风格」与「硬性约束」两栏，理由是后者要编译进闸门。
 * 但闸门读的是 [com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy] 里按动作类别开的权限开关，
 * 从未读过人格内容 —— 两栏最终都只是拼进同一段提示词。合成一栏后：
 *
 *  - 用户的文字必须**原样**进 prompt，不能被改写或吞掉（他写的「不要删 X」得留着）；
 *  - 空人格**什么都不加**，基础指令一个字不动（否则每轮都白付一段 token）；
 *  - 拼装是纯函数，同样的输入永远同样的输出。
 */
class PersonaComposerTest {
    @Test
    fun emptyPersona_leavesBaseUnchanged() {
        val base = "基础指令"
        assertEquals(base, PersonaComposer.compose(base, AiPersona()))
    }

    @Test
    fun blankPrompt_isNotAdded() {
        assertEquals("基础指令", PersonaComposer.compose("基础指令", AiPersona(prompt = "   ")))
    }

    @Test
    fun persona_isAppendedAfterBase() {
        val composed = PersonaComposer.compose("基础指令", AiPersona(prompt = "简短直接"))
        assertTrue("基础指令必须完整保留在最前面", composed.startsWith("基础指令"))
        assertTrue(composed.contains("简短直接"))
    }

    /**
     * 用户写的约束必须原样进 prompt。
     *
     * 这是「约束只写在提示词里」这个选择的直接后果：模型会不会遵守取决于
     * 这句话有没有被送进去，所以一个字都不能丢。
     */
    @Test
    fun promptTextIsPreservedVerbatim() {
        val text = "说话简短直接。\n- 不要建议删除文件\n- 不要编造内容"
        val composed = PersonaComposer.compose("基础指令", AiPersona(prompt = text))
        assertTrue("用户写的每一行都必须原样出现", composed.contains(text))
    }

    @Test
    fun multilinePrompt_keepsSectionHeader() {
        val composed = PersonaComposer.compose("基础指令", AiPersona(prompt = "先给结论，再给理由"))
        assertTrue("必须有一个小节标题把人格与基础指令分开", composed.contains("## 说话风格与约束"))
    }
}
