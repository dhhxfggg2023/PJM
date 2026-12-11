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

    /**
     * `reasoning_content` 是**另一件事**，不能算「不支持思考强度」。
     *
     * 实机复现过：DeepSeek 思考模式下带 tools 的请求漏传上一轮的
     * `reasoning_content`，服务端回 400「必须在思考模式里回传」。
     * 旧判据只在原文里找 `reasoning`，于是把它当成「思考强度被拒」，
     * 结果是跳过后面本来能用的档位，并给用户一句**错误的**建议
     * （「改成『不指定』」）—— 照做也没用，因为真正缺的是历史里的推理过程。
     */
    @Test
    fun reasoningContentProtocolError_isNotAReasoningEffortRejection() {
        assertFalse(
            isReasoningRejection(
                """{"error":{"message":"The `reasoning_content` in the thinking mode must be passed back to the API.""",
            ),
        )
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
