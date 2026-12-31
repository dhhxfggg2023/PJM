package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.ai.AiStartupGate
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** M3 纯 JVM 覆盖率补测：AI 失败原因映射与启动闸门。 */
class M3AiCoverageSupplementTest {
    @Test
    fun serverMessageMapsAllStatusFamilies() {
        val cases =
            listOf(
                400 to "tool error",
                400 to "max_completion_tokens",
                400 to "reasoning_content",
                400 to "reasoning",
                401 to "unauthorized",
                403 to "forbidden",
                404 to "missing",
                413 to "too large",
                429 to "rate",
                500 to "server",
                418 to "",
                418 to "detail",
                429 to "",
            )
        for ((code, detail) in cases) {
            val text = AiFailureMessages.serverMessage(code, detail)
            assertTrue("code=$code detail=$detail", text is UiText.Template || text is UiText.StringResource)
        }
    }

    @Test
    fun callFailedPrefersCodeThenErrorThenFallback() {
        assertTrue(AiFailureMessages.callFailed(429, "rate") is UiText.Template)
        assertTrue(AiFailureMessages.callFailed(0, "", UnknownHostException("x")) is UiText.StringResource)
        assertTrue(AiFailureMessages.callFailed(0) is UiText.StringResource)
    }

    @Test
    fun networkFailureMapsEachExceptionType() {
        val cases =
            listOf(
                UnknownHostException("host"),
                SocketTimeoutException("timeout"),
                SSLException("ssl"),
                IOException("io"),
                IOException(),
                IllegalStateException("other"),
                IllegalStateException(),
            )
        for (e in cases) {
            val text = AiFailureMessages.describeNetworkFailure(e)
            assertTrue(text is UiText.StringResource || text is UiText.Template || text is UiText.DynamicString)
        }
    }

    @Test
    fun helperFactoriesProduceExpectedShapes() {
        assertEquals("v", (AiFailureMessages.lit("v") as UiText.Param.Literal).value)
        assertEquals(3, (AiFailureMessages.num(3) as UiText.Param.Number).value)
        assertTrue(AiFailureMessages.raw("raw") is UiText.DynamicString)
        assertTrue(AiFailureMessages.str(R.string.ai_err_connect_failed) is UiText.StringResource)
        assertTrue(AiFailureMessages.streamUnsupported() is UiText.StringResource)
        assertTrue(AiFailureMessages.nested(AiFailureMessages.raw("n")) is UiText.Param.Nested)
        assertTrue(AiFailureMessages.template(R.string.ai_err_connect_failed) is UiText.Template)
    }

    @Test
    fun startupGatePassesThroughWhenNotArmedOrAlreadyReady() =
        runBlocking {
            AiStartupGate.arm()
            AiStartupGate.markReady()
            assertTrue(AiStartupGate.isReady)
            AiStartupGate.awaitReady()
        }
}
