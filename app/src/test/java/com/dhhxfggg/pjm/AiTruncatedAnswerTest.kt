package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiEndReason
import com.dhhxfggg.pjm.domain.ai.TRUNCATED_STREAM_MARK
import com.dhhxfggg.pjm.domain.ai.withTruncationMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 截断的回答必须**落库之后**仍然看得出不完整。
 *
 * ### 防的是什么
 * 流在中途断掉时，收到的内容与「模型答完了」在文本上完全一样。
 * 只把「截断」记在界面状态里的话，重开会话后那条回答看上去就是一条正常回答 ——
 * 而它停在半句话上，用户无法分辨，模型下一轮也会把它当成已经说完的结论。
 */
class AiTruncatedAnswerTest {
    @Test
    fun completedAnswerIsLeftAlone() {
        assertEquals("完整回答。", withTruncationMark("完整回答。", AiEndReason.COMPLETED))
    }

    @Test
    fun truncatedAnswerGetsTheMark() {
        val text = withTruncationMark("说到一半", AiEndReason.TRUNCATED)
        assertTrue("截断的回答必须带标记，实际：$text", text.endsWith(TRUNCATED_STREAM_MARK))
        assertTrue("原文不能被截掉", text.startsWith("说到一半"))
    }

    @Test
    fun markIsNotEmptyAndReadable() {
        // 标记会直接进用户看到的正文，所以它必须是一句人话
        assertTrue(TRUNCATED_STREAM_MARK.isNotBlank())
        assertTrue("标记要说明「不完整」", TRUNCATED_STREAM_MARK.contains("不完整"))
    }
}
