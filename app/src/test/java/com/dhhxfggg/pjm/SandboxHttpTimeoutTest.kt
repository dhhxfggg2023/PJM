package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.sandbox.HostHttpBridge
import com.dhhxfggg.pjm.domain.sandbox.HttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpFetcher
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 墙钟预算必须穿过 JNI 边界：native 的中断回调掐不断 OkHttp 的 connect/read，
 * 所以剩下的预算存在 bridge 实例里，request 的四 String 签名保持不变。
 */
class SandboxHttpTimeoutTest {
    /** 故意忽略预算、模拟 OkHttp 阻塞在 socket 上的抓取器。 */
    private class SleepyFetcher : HttpFetcher {
        override suspend fun fetchWithBudget(
            url: String,
            method: String,
            headers: Map<String, String>,
            body: String?,
            timeoutMs: Long,
        ): SandboxHttpFetcher.Outcome {
            // 真实抓取器只在调用方取消协程时才 cancel() OkHttp；
            // 刻意忽略 timeoutMs，保证「只传 budget 但没人执行超时」也会失败。
            delay(10_000)
            return SandboxHttpFetcher.Outcome.Ok(status = 200, body = "too late", finalUrl = url)
        }
    }

    @Test
    fun requestReturnsFailedJsonWhenBudgetExpires() {
        val bridge = HostHttpBridge(SleepyFetcher())
        bridge.beginEvaluation(System.nanoTime() + 100L * 1_000_000L)

        val started = System.currentTimeMillis()
        val raw = bridge.request("http://example.invalid", "GET", "{}", null)
        val elapsed = System.currentTimeMillis() - started

        val root = Json.parseToJsonElement(raw).jsonObject
        assertEquals(false, root["ok"]?.jsonPrimitive?.content?.toBooleanStrict())
        assertEquals("网络请求超时", root["error"]?.jsonPrimitive?.content)
        assertTrue("超时必须很快返回，实际 " + elapsed + "ms", elapsed < 2_000)
    }

    @Test
    fun requestFailureClearsDeadlineForBridgeReuse() {
        val bridge = HostHttpBridge(SleepyFetcher())
        bridge.beginEvaluation(System.nanoTime() + 100L * 1_000_000L)
        val first = bridge.request("http://example.invalid", "GET", "{}", null)
        assertTrue("第一次请求必须超时", first.contains("网络请求超时"))
        bridge.endEvaluation()

        val started = System.currentTimeMillis()
        val raw = bridge.request("http://example.invalid", "GET", "{}", null)
        val elapsed = System.currentTimeMillis() - started
        assertEquals("{\"ok\":true,\"status\":200,\"url\":\"http://example.invalid\",\"body\":\"too late\"}", raw)
        assertTrue("上一次求值的截止时间不能泄漏到下一次，实际 " + elapsed + "ms", elapsed >= 100)
    }

    @Test
    fun evaluatePublishesDeadlineToBridge() {
        val source =
            File("src/main/java/com/dhhxfggg/pjm/domain/sandbox/QuickJsEngine.kt")
                .readText(Charsets.UTF_8)
        val evaluateBody = source.substringAfter("fun evaluate(").substringBefore("private fun parseResult")
        assertTrue(
            "evaluate 必须把墙钟预算写进 bridge 实例，否则 native http.request 拿不到剩余预算",
            evaluateBody.contains("http?.beginEvaluation("),
        )
    }

    @Test
    fun requestWithoutEvaluationDoesNotForceTimeout() {
        val bridge = HostHttpBridge(SleepyFetcher())
        bridge.beginEvaluation(0L)
        val started = System.currentTimeMillis()
        val raw = bridge.request("http://example.invalid", "GET", "{}", null)
        val elapsed = System.currentTimeMillis() - started
        assertEquals("{\"ok\":true,\"status\":200,\"url\":\"http://example.invalid\",\"body\":\"too late\"}", raw)
        assertTrue("deadline=0 表示没有墙钟预算，实际 " + elapsed + "ms", elapsed >= 100)
    }
}
