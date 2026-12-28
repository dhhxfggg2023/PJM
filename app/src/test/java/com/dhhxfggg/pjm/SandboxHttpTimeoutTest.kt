package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.sandbox.HostHttpBridge
import com.dhhxfggg.pjm.domain.sandbox.HttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpFetcher
import kotlinx.coroutines.CompletableDeferred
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
    /** 故意忽略 timeoutMs、靠门控信号结束的抓取器，取代原来 10s 的固定睡眠。 */
    private class GatedFetcher : HttpFetcher {
        val release = CompletableDeferred<Unit>()

        override suspend fun fetchWithBudget(
            url: String,
            method: String,
            headers: Map<String, String>,
            body: String?,
            timeoutMs: Long,
        ): SandboxHttpFetcher.Outcome {
            // 模拟 OkHttp 阻塞在 socket 上：既不读 timeoutMs，也不靠固定长 sleep。
            // 有预算时由 withTimeoutOrNull 取消本协程；无预算时由测试 release 放行。
            try {
                release.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            }
            return SandboxHttpFetcher.Outcome.Ok(status = 200, body = "too late", finalUrl = url)
        }
    }

    @Test
    fun requestReturnsFailedJsonWhenBudgetExpires() {
        val fetcher = GatedFetcher()
        val bridge = HostHttpBridge(fetcher)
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
        val firstFetcher = GatedFetcher()
        val firstBridge = HostHttpBridge(firstFetcher)
        firstBridge.beginEvaluation(System.nanoTime() + 100L * 1_000_000L)
        val first = firstBridge.request("http://example.invalid", "GET", "{}", null)
        assertTrue("第一次请求必须超时", first.contains("网络请求超时"))
        firstBridge.endEvaluation()
        // 第二次用全新 bridge 实例，模拟新一次求值（生产每次 evaluate 都会新建 HostHttpBridge）

        val secondFetcher = GatedFetcher()
        val bridge = HostHttpBridge(secondFetcher)
        secondFetcher.release.complete(Unit)
        val started = System.currentTimeMillis()
        val raw = bridge.request("http://example.invalid", "GET", "{}", null)
        val elapsed = System.currentTimeMillis() - started
        assertEquals("{\"ok\":true,\"status\":200,\"url\":\"http://example.invalid\",\"body\":\"too late\"}", raw)
        assertTrue("上一次求值的截止时间不能泄漏到下一次，实际 " + elapsed + "ms", elapsed < 2_000)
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
        val fetcher = GatedFetcher()
        val bridge = HostHttpBridge(fetcher)
        fetcher.release.complete(Unit)
        bridge.beginEvaluation(0L)
        val started = System.currentTimeMillis()
        val raw = bridge.request("http://example.invalid", "GET", "{}", null)
        val elapsed = System.currentTimeMillis() - started
        assertEquals("{\"ok\":true,\"status\":200,\"url\":\"http://example.invalid\",\"body\":\"too late\"}", raw)
        assertTrue("deadline=0 表示没有墙钟预算，实际 " + elapsed + "ms", elapsed < 2_000)
    }
}
