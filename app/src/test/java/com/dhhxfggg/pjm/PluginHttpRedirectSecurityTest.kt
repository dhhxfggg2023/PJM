package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import com.dhhxfggg.pjm.domain.plugin.PluginHttpRequest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * 插件 HTTP 桥的重定向安全：跨源剥离凭据头、标准方法迁移与同域凭据保留。
 *
 * 用两个不同端口的 MockWebServer 构成天然不同 origin；URL 统一显式取 http://127.0.0.1:<port>/...，
 * 不依赖本机 hosts 把 127.0.0.1 反解成哪个主机名（MockWebServer.url 默认取本地主机名，可能不是 127.0.0.1）。
 */
class PluginHttpRedirectSecurityTest {
    private lateinit var serverA: MockWebServer
    private lateinit var serverB: MockWebServer

    @Before
    fun setUp() {
        serverA = MockWebServer()
        serverA.start()
        serverB = MockWebServer()
        serverB.start()
    }

    @After
    fun tearDown() {
        serverA.shutdown()
        serverB.shutdown()
    }

    private val bridge: PluginHttpBridge by lazy { PluginHttpBridge() }

    private val allowHosts = setOf("127.0.0.1")

    @Test
    fun executeCrossOriginRedirectStripsCredentialHeaders() {
        serverA.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "http://127.0.0.1:${serverB.port}/next"),
        )
        serverB.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val response =
            bridge.execute(
                PluginHttpRequest(
                    url = "http://127.0.0.1:${serverA.port}/start",
                    headers = mapOf("Authorization" to "Bearer secret", "x-api-key" to "key1"),
                ),
                allowHosts = allowHosts,
            )

        assertEquals("跨源目标仍应正常响应，实际 $response", 200, response.status)
        val recorded = serverB.takeRequest(5, TimeUnit.SECONDS) ?: error("第二跳未到达 serverB")
        assertNull("跨源跳转不得携带 Authorization", recorded.getHeader("Authorization"))
        assertNull("跨源跳转不得携带 x-api-key", recorded.getHeader("x-api-key"))
    }

    @Test
    fun executeStreamSeeOtherChangesPostToGetAndStripsCredentialsCrossOrigin() {
        serverA.enqueue(
            MockResponse()
                .setResponseCode(303)
                .setHeader("Location", "http://127.0.0.1:${serverB.port}/done"),
        )
        serverB.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/plain")
                .setBody("done"),
        )

        val result =
            bridge.executeStream(
                PluginHttpRequest(
                    url = "http://127.0.0.1:${serverA.port}/start",
                    method = "POST",
                    headers = mapOf("Authorization" to "Bearer secret"),
                    body = "payload",
                ),
                allowHosts = allowHosts,
            ) { _, _ -> true }

        assertEquals("流式桥接非 SSE 响应应读回 200，实际 $result", 200, result.status)
        assertEquals("done", result.body)
        val recorded = serverB.takeRequest(5, TimeUnit.SECONDS) ?: error("第二跳未到达 serverB")
        assertEquals("303 后非 GET/HEAD 方法必须改为 GET", "GET", recorded.method)
        assertEquals("303 改 GET 后不得保留请求体", "", recorded.body.readUtf8())
        assertNull("跨源跳转不得携带 Authorization", recorded.getHeader("Authorization"))
    }

    @Test
    fun executeSameOriginRedirectKeepsCredentialHeaders() {
        serverA.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "http://127.0.0.1:${serverA.port}/next"),
        )
        serverA.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val response =
            bridge.execute(
                PluginHttpRequest(
                    url = "http://127.0.0.1:${serverA.port}/start",
                    headers = mapOf("Authorization" to "Bearer secret", "x-api-key" to "key1"),
                ),
                allowHosts = allowHosts,
            )

        assertEquals(200, response.status)
        val first = serverA.takeRequest(5, TimeUnit.SECONDS) ?: error("第一跳未到达 serverA")
        val second = serverA.takeRequest(5, TimeUnit.SECONDS) ?: error("第二跳未到达 serverA")
        assertEquals("/start", first.path)
        assertEquals("/next", second.path)
        assertEquals("同源跳转必须保留 Authorization", "Bearer secret", second.getHeader("Authorization"))
        assertEquals("key1", second.getHeader("x-api-key"))
    }

    @Test
    fun executeTemporaryRedirectKeepsPostMethodAndBody() {
        serverA.enqueue(
            MockResponse()
                .setResponseCode(307)
                .setHeader("Location", "http://127.0.0.1:${serverA.port}/retry"),
        )
        serverA.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val response =
            bridge.execute(
                PluginHttpRequest(
                    url = "http://127.0.0.1:${serverA.port}/submit",
                    method = "POST",
                    headers = mapOf("Authorization" to "Bearer secret", "Content-Type" to "text/plain"),
                    body = "payload",
                ),
                allowHosts = allowHosts,
            )

        assertEquals(200, response.status)
        val first = serverA.takeRequest(5, TimeUnit.SECONDS) ?: error("第一跳未到达 serverA")
        val second = serverA.takeRequest(5, TimeUnit.SECONDS) ?: error("第二跳未到达 serverA")
        assertEquals("/submit", first.path)
        assertEquals("/retry", second.path)
        assertEquals("307 跳转必须保持 POST 方法", "POST", second.method)
        assertEquals("307 跳转必须保持请求体", "payload", second.body.readUtf8())
        assertEquals("同源 307 保留 Authorization", "Bearer secret", second.getHeader("Authorization"))
    }
}
