package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ThinkSplit
import com.dhhxfggg.pjm.domain.ai.splitThinkTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 落库前的 `<think>` 拆分（领域层）。
 *
 * 旧实现只在界面渲染时剥离标签，库里仍是带标签的整段原文，下一轮请求又把思考草稿当正式回答回喂。
 */
class ThinkTagPersistenceTest {
    @Test
    fun closedThinkBlock_isSeparatedFromVisibleBody() {
        val split = splitThinkTags("<think>先分析合同条款</think>最终结论是……")
        assertEquals("先分析合同条款", split.reasoning)
        assertEquals("最终结论是……", split.body)
    }

    @Test
    fun onlyThinkWithoutBody_yieldsEmptyVisibleBody() {
        val split = splitThinkTags("<think>只有思考没有正文</think>")
        assertEquals("只有思考没有正文", split.reasoning)
        assertEquals("", split.body)
    }

    @Test
    fun unclosedThink_isTreatedAsReasoning() {
        val split = splitThinkTags("开头<think>被截断的思考")
        assertEquals("被截断的思考", split.reasoning)
        assertEquals("开头", split.body)
    }

    @Test
    fun plainAnswer_isUnchanged() {
        val split = splitThinkTags("普通回答")
        assertNull(split.reasoning)
        assertEquals("普通回答", split.body)
    }

    @Test
    fun renderedUiParserAndDomainSplitterAgree() {
        val raw = "前缀<think>推理中</think>正文"
        val ui =
            com.dhhxfggg.pjm.ui.screen.chat
                .parseThinkTags(raw)
        val domain: ThinkSplit = splitThinkTags(raw)
        assertEquals(ui.body, domain.body)
        assertEquals(ui.reasoning, domain.reasoning)
    }
}
