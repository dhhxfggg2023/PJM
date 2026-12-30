package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.net.DownloadRequest
import com.dhhxfggg.pjm.domain.net.applyHeaders
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 下载请求头策略纯 JVM 单测：Referer 透传、凭据占位符仅 HTTPS 443 同域生效。 */
class DownloadHeaderPolicyTest {
    private fun request(
        url: String,
        headers: Map<String, String>,
    ) = DownloadRequest(url = url, target = File("target.bin"), headers = headers)

    @Test
    fun customHeadersArePassedThrough() {
        val req = request("https://example.com/a.zip", mapOf("Referer" to "https://example.com/", "User-Agent" to "PJM"))
        val built = applyHeaders(Request.Builder().url(req.url), req).build()
        assertEquals("https://example.com/", built.header("Referer"))
        assertEquals("PJM", built.header("User-Agent"))
    }

    @Test
    fun credentialPlaceholderIsStrippedOnHttpAndCrossOrigin() {
        val http = request("http://example.com/a.zip", mapOf("Authorization" to "<pjm-credential>"))
        assertTrue(applyHeaders(Request.Builder().url(http.url), http).build().header("Authorization").isNullOrEmpty())
        val cross =
            request(
                "https://example.com/a.zip",
                mapOf("Authorization" to "<pjm-credential>"),
            )
        val redirected = applyHeaders(Request.Builder().url("https://evil.com/a.zip"), cross).build()
        assertTrue(redirected.header("Authorization").isNullOrEmpty())
    }

    @Test
    fun credentialPlaceholderSurvivesHttps443SameOrigin() {
        val req = request("https://example.com/a.zip", mapOf("Authorization" to "<pjm-credential>"))
        val built = applyHeaders(Request.Builder().url(req.url), req).build()
        assertEquals("<pjm-credential>", built.header("Authorization"))
    }

    @Test
    fun headerInjectionNewlinesAreDropped() {
        val req = request("https://example.com/a.zip", mapOf("X-Bad" to "a\r\nInjected: 1"))
        val built = applyHeaders(Request.Builder().url(req.url), req).build()
        assertEquals(null, built.header("X-Bad"))
    }
}
