package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.screen.chat.parseThinkTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * <think>...</think> 思考段的拆分。
 *
 * 这是「流式与落库两条路径共用同一套拆分」的落点：
 * 拆错了要么思考内容混进正文，要么正文被吞掉。用测试锁住这些边界。
 */
class ChatThinkParsingTest {
    @Test
    fun noThinkTag_returnsBodyUnchanged() {
        val parsed = parseThinkTags("这是普通回答。")
        assertNull(parsed.reasoning)
        assertEquals("这是普通回答。", parsed.body)
    }

    @Test
    fun closedTag_splitsReasoningAndBody() {
        val parsed = parseThinkTags("<think>先分析问题</think>最终答案")
        assertEquals("先分析问题", parsed.reasoning)
        assertEquals("最终答案", parsed.body)
    }

    @Test
    fun textAroundTag_isPreserved() {
        val parsed = parseThinkTags("开头\n<think> 推理中 </think>\n结尾\n")
        assertEquals("推理中", parsed.reasoning)
        assertEquals("开头\n\n结尾", parsed.body)
    }

    @Test
    fun unclosedTag_treatsRemainderAsReasoning() {
        val parsed = parseThinkTags("前缀<think>还没写完的思考")
        assertEquals("还没写完的思考", parsed.reasoning)
        assertEquals("前缀", parsed.body)
    }

    @Test
    fun emptyReasoning_isStillExtracted() {
        val parsed = parseThinkTags("<think></think>答案")
        assertEquals("", parsed.reasoning)
        assertEquals("答案", parsed.body)
    }
}
