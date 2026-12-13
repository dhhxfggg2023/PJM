package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.ui.screen.chat.personaOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 人格切换弹窗的行：**有几份人格就几行**。
 *
 * 真机上出现过「库里 2 份人格、弹窗 3 个选项」：代码额外插了一行「跟随默认」，
 * 而默认那份人格在下面又列了一次，用户按份数一数就以为凭空多了一份。
 * 这里守住行数与映射，不再靠界面目测。
 */
class PersonaOptionsTest {
    private val book =
        AiPersonaBook(
            personas =
                listOf(
                    AiPersona(id = "default", name = "甲"),
                    AiPersona(id = "p2", name = "乙"),
                ),
            defaultId = "default",
        )

    /** 2 份人格 = 2 行，顺序与人格列表一致（不补「跟随默认」这种伪行） */
    @Test
    fun oneRowPerPersona() {
        val options = personaOptions(book, sessionPersonaId = null)
        assertEquals(2, options.size)
        assertEquals(listOf("default", "p2"), options.map { it.persona.id })
    }

    /** 跟随默认时打勾的是默认那份人格，且只有一行打勾 */
    @Test
    fun followingDefaultChecksTheDefaultPersona() {
        val options = personaOptions(book, sessionPersonaId = null)
        assertTrue(options.first { it.persona.id == "default" }.selected)
        assertEquals(1, options.count { it.selected })
    }

    /** 点默认那份 = 跟随默认（写回 null）；点别的则固定到那份 */
    @Test
    fun pickingDefaultMeansFollowDefault() {
        val options = personaOptions(book, sessionPersonaId = null)
        assertNull(options.first { it.persona.id == "default" }.pick)
        assertEquals("p2", options.first { it.persona.id == "p2" }.pick)
    }

    /** 会话已指定某份人格时，打勾的是那一份 */
    @Test
    fun pinnedSessionChecksThatPersona() {
        val options = personaOptions(book, sessionPersonaId = "p2")
        assertTrue(options.first { it.persona.id == "p2" }.selected)
        assertEquals(1, options.count { it.selected })
    }

    /** 会话指定的那份被删掉后，仍回落到默认那份，不能一行都不选 */
    @Test
    fun deletedPersonaFallsBackToDefaultRow() {
        val options = personaOptions(book, sessionPersonaId = "gone")
        assertTrue(options.first { it.persona.id == "default" }.selected)
    }
}
