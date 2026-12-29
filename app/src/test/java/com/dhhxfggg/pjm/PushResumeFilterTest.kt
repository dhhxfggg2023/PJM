package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.PushResumeFilter
import org.junit.Assert.assertEquals
import org.junit.Test

/** S31：停止后再发送应只计划未传过的文件，且旧电脑端查询失败时保持 fail-open。 */
class PushResumeFilterTest {
    @Test
    fun excludesKeysAlreadyOnPc() {
        val all =
            listOf(
                "images|a",
                "images|b",
                "videos|a",
            )
        val pushed = setOf("images|a")
        assertEquals(
            listOf("images|b", "videos|a"),
            PushResumeFilter.pendingKeys(all, pushed),
        )
    }

    @Test
    fun nullLedgerFallsBackToFullPlan() {
        val all = listOf("images|a", "images|b")
        assertEquals(all, PushResumeFilter.pendingKeys(all, null))
    }
}
