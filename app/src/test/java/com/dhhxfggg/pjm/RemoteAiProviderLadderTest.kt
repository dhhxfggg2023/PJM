package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.isReasoningRejection
import com.dhhxfggg.pjm.domain.ai.shouldSkipVariant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 请求降级阶梯的**决策**契约测试。
 *
 * ### 防的是什么
 * 服务端 400 明确说 `reasoning_effort` 不接受时，阶梯里后面那几档只要还带着
 * 思考强度，就必然同样被拒 —— 白撞两三次 400。这几步里任何一次换成 5xx 或断流，
 * 阶梯就会提前返回，用户于是看到「时不时提示不支持思考强度」。
 * 修复方式是记住「这个字段被拒了」，跳过后续仍带它的档位。
 *
 * ### 这个测试覆盖什么、不覆盖什么
 * 覆盖：**跳过判据本身**（`shouldSkipVariant` / `isReasoningRejection`）。
 * 不覆盖：完整的 HTTP 降级流程（要假网关）。所以它钉的是修复点，不是端到端行为 ——
 * 这句话必须留着，否则容易被误读成「阶梯已经测过了」。
 */
class RemoteAiProviderLadderTest {
    @Test
    fun reasoningRejection_isRecognizedFromServerBody() {
        assertTrue(isReasoningRejection("""{"error":{"message":"reasoning_effort is not supported"}}"""))
        assertTrue(isReasoningRejection("""{"error":{"message":"Unsupported Reasoning Effort"}}"""))
        assertFalse(isReasoningRejection("""{"error":{"message":"messages: text content blocks must be non-empty"}}"""))
        assertFalse(isReasoningRejection(""))
    }

    @Test
    fun otherRejections_doNotCountAsReasoningRejection() {
        // 工具清单被拒时**不能**顺带跳过思考强度档位：
        // 那是另一件事，跳了会把本来可用的请求也不再试。
        assertFalse(isReasoningRejection("""{"error":{"message":"tools is not supported by this model"}}"""))
        assertFalse(isReasoningRejection("""{"error":{"message":"max_completion_tokens is required"}}"""))
    }

    @Test
    fun afterReasoningRejection_variantsThatStillSendItAreSkipped() {
        assertTrue("带思考强度的档位必须跳过", shouldSkipVariant(withReasoning = true, skipReasoning = true))
        assertFalse("不带思考强度的档位必须继续试", shouldSkipVariant(withReasoning = false, skipReasoning = true))
    }

    @Test
    fun nothingIsSkippedBeforeAnyRejection() {
        assertFalse(shouldSkipVariant(withReasoning = true, skipReasoning = false))
        assertFalse(shouldSkipVariant(withReasoning = false, skipReasoning = false))
    }
}
