package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.ai.ToolImage
import com.dhhxfggg.pjm.domain.ai.shouldRetryWithoutVision
import com.dhhxfggg.pjm.domain.util.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 视觉能力降级的判定契约。
 *
 * 关键边界：网络不好（超时/连不上/5xx）与「模型本来就不能识别」必须分开 ——
 * 前者去掉图重试也没用，不能误判成模型不支持。
 * 只有服务端明确拒绝（4xx）+ 请求确实带图，才触发去图重试。
 */
class VisionFallbackTest {
    private val failed = AiResult.Failed(UiText.DynamicString("服务返回 400"))
    private val notice = "当前模型无法查看图片"

    private fun requestWithInputImage() = AiRequest(task = AiTask.QA, prompt = "sys", inputImage = byteArrayOf(1, 2, 3), inputMimeType = "image/png")

    private fun requestWithHistoryImage() =
        AiRequest(
            task = AiTask.QA,
            prompt = "sys",
            history =
                listOf(
                    AiMessage(role = "user", content = "看图", images = listOf(ToolImage(byteArrayOf(1), "image/png"))),
                ),
        )

    @Test
    fun hasImages_detectsBothImageSources() {
        assertTrue(requestWithInputImage().hasImages)
        assertTrue(requestWithHistoryImage().hasImages)
        assertFalse(AiRequest(task = AiTask.QA, prompt = "sys").hasImages)
    }

    @Test
    fun withoutImages_stripsBothSourcesAndInjectsNotice() {
        val stripped =
            requestWithHistoryImage()
                .copy(
                    inputImage = byteArrayOf(9),
                    // 聊天附件走多图通道；只清单数位的话，降级重试会把同一批图再发一遍
                    inputImages = listOf(ToolImage(byteArrayOf(7), "image/png")),
                ).withoutImages(notice)
        assertNull(stripped.inputImage)
        assertNull(stripped.inputMimeType)
        assertTrue(stripped.inputImages.isEmpty())
        assertTrue(stripped.history.none { it.images.isNotEmpty() })
        assertTrue(stripped.prompt.contains(notice))
        // 正文不变
        assertEquals("看图", stripped.history.single().content)
    }

    @Test
    fun retry_when4xxAndHasImages() {
        assertTrue(shouldRetryWithoutVision(failed, lastRejected = true, requestWithInputImage()))
        assertTrue(shouldRetryWithoutVision(failed, lastRejected = true, requestWithHistoryImage()))
    }

    @Test
    fun noRetry_whenNetworkErrorEvenWithImage() {
        // 网络错误/超时/5xx：rejected=false，去掉图也救不回来，不能当成模型不支持看图
        assertFalse(shouldRetryWithoutVision(failed, lastRejected = false, requestWithInputImage()))
    }

    @Test
    fun noRetry_whenNoImageEvenIfRejected() {
        // 没带图却 400（模型名错/key 无效等），去图重试无意义
        assertFalse(
            shouldRetryWithoutVision(failed, lastRejected = true, AiRequest(task = AiTask.QA, prompt = "sys")),
        )
    }

    @Test
    fun noRetry_whenAlreadySucceeded() {
        val success = AiResult.Success("回答")
        assertFalse(shouldRetryWithoutVision(success, lastRejected = true, requestWithInputImage()))
    }
}
