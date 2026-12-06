package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.PersonaComposer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 人格与硬规则的**拼装**契约测试。
 *
 * ### 为什么这组断言必须有
 *
 * 两栏分开是有安全含义的：
 *  - 人格 → 拼进 system prompt，模型「知道」；
 *  - 硬规则 → 目前也拼进 prompt，但**将来**要编译进闸门。
 *
 * 所以「硬规则必须在人格**之后**」这条顺序不能被改 ——
 * 提示词里越靠后的内容越被遵守，规则放前面会被后面的语气偏好稀释。
 *
 * 另一个不能破的：**人格不能覆盖规则**。
 */
class PersonaComposerTest {
    @Test
    fun emptyPersona_leavesBaseUnchanged() {
        val base = "基础指令"
        val composed = PersonaComposer.compose(base, AiPersona())
        assertEquals(base, composed)
    }

    @Test
    fun persona_isAppendedAfterBase() {
        val composed = PersonaComposer.compose("基础指令", AiPersona(persona = "简短直接"))
        assertTrue(composed.startsWith("基础指令"))
        assertTrue(composed.contains("简短直接"))
    }

    @Test
    fun hardRules_comeAfterPersona() {
        val composed =
            PersonaComposer.compose(
                base = "基础指令",
                persona = AiPersona(persona = "简短直接", hardRules = listOf("不要建议删除文件")),
            )
        val personaAt = composed.indexOf("简短直接")
        val ruleAt = composed.indexOf("不要建议删除文件")
        assertTrue(personaAt >= 0)
        assertTrue(ruleAt >= 0)
        // 规则必须在人格**之后**
        assertTrue("硬规则必须排在人格之后", ruleAt > personaAt)
    }

    @Test
    fun hardRules_areMarkedAsBinding() {
        val composed =
            PersonaComposer.compose(
                base = "基础指令",
                persona = AiPersona(hardRules = listOf("规则一", "规则二")),
            )
        assertTrue(composed.contains("规则一"))
        assertTrue(composed.contains("规则二"))
        // 必须明说规则优先于风格 —— 否则模型会把风格当成更高优先级
        assertTrue(composed.contains("优先"))
    }

    @Test
    fun blankPersona_isNotAdded() {
        val composed = PersonaComposer.compose("基础指令", AiPersona(persona = "   "))
        assertEquals("基础指令", composed)
    }

    @Test
    fun emptyRuleList_addsNoRuleSection() {
        val composed = PersonaComposer.compose("基础指令", AiPersona(persona = "简短直接"))
        assertFalse(composed.contains("硬性约束"))
    }
}
