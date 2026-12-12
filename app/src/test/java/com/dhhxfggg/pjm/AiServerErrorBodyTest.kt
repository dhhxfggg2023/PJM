package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.isInvalidEventStream
import com.dhhxfggg.pjm.domain.ai.serverErrorInBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * 「200 里带错误体」的识别。
 *
 * ### 防的是什么
 * 网关把上游的拒绝原样包一层 200 是常见做法（也有中转站把 401 变成 200）。
 * 只按状态码判断时，这种响应会被当成一次成功的请求：流式路径解析不出任何增量，
 * 整轮的结论只剩一句「服务返回了空内容」—— 真正的理由（哪个字段不被接受）被丢掉，
 * 而「换个请求形状再试」的降级阶梯也因此停在第一档。
 *
 * 所以 `serverErrorOf` 必须能在两种形状里取到原文，并且**不能**把正常的
 * 回答 / 普通 JSON / HTML 错误页误判成错误体。
 */
class AiServerErrorBodyTest {
    @Test
    fun openAiStyleObjectErrorKeepsTheMessage() {
        assertEquals(
            "模型不存在",
            serverErrorInBody("""{"error":{"message":"模型不存在","type":"invalid_request_error"}}"""),
        )
    }

    @Test
    fun plainStringErrorIsAccepted() {
        assertEquals("quota exceeded", serverErrorInBody("""{"error":"quota exceeded"}"""))
    }

    @Test
    fun objectWithoutMessageKeepsTheWholeThing() {
        // 网关自定义错误体里常常只有 code/hint —— 丢掉它们等于把唯一线索扔掉
        val got = serverErrorInBody("""{"error":{"code":4001,"hint":"unsupported parameter"}}""")
        assertTrue("至少要带上 code 与 hint，实际：$got", got != null && got.contains("4001") && got.contains("unsupported"))
    }

    @Test
    fun normalCompletionIsNotAnError() {
        assertNull(serverErrorInBody("""{"choices":[{"message":{"content":"你好"}}]}"""))
    }

    @Test
    fun ordinarySseChunkIsNotAnError() {
        assertNull(serverErrorInBody("""{"choices":[{"delta":{"content":"你好"},"index":0}]}"""))
    }

    @Test
    fun usageOnlyChunkIsNotAnError() {
        assertNull(serverErrorInBody("""{"choices":[],"usage":{"prompt_tokens":3,"completion_tokens":1}}"""))
    }

    @Test
    fun nullErrorFieldIsNotAnError() {
        // {"error":null} 是「没有错误」的另一种写法，不能读成原文 "null"
        assertNull(serverErrorInBody("""{"error":null}"""))
    }

    @Test
    fun htmlFailurePageIsNotMistakenForAnErrorBody() {
        // 反向代理挂了会回 HTML：它不是 JSON，交给上层按状态码/网络错误处理
        assertNull(serverErrorInBody("<html><body>502 Bad Gateway</body></html>"))
    }

    @Test
    fun emptyBodyIsNotAnErrorBody() {
        assertNull(serverErrorInBody(""))
    }

    @Test
    fun invalidContentTypeIsRecognised() {
        // okhttp-sse 在「2xx 但 Content-Type 不是 event-stream」时抛这句文案；
        // 认出来才能让阶梯降级到非流式那一档（否则「中转站能非流式不能流式」永远报错）
        assertTrue(isInvalidEventStream(IOException("Invalid content-type: application/json; charset=utf-8")))
    }

    @Test
    fun networkFailuresAreNotTreatedAsRejections() {
        assertFalse(isInvalidEventStream(SocketTimeoutException("timeout")))
        assertFalse(isInvalidEventStream(IOException("unexpected end of stream")))
        assertFalse(isInvalidEventStream(null))
    }
}
