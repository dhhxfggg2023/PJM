package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.PublicOnlyDns
import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpPolicy
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

/**
 * 沙箱网络出口的抓取行为：逐跳重定向、体积上限、真实发请求。
 *
 * 用 MockWebServer 而不是打真实站点：安全规则必须能在离线环境里穷举，
 * 否则「重定向到内网被拦住」这类关键行为就只能靠人工碰运气验证。
 */
class SandboxHttpFetcherTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /**
     * 放行 MockWebServer 实际绑定的主机名。
     *
     * 不硬编码 127.0.0.1：这台机器上 localhost 解析到的名字并不是回环地址，
     * 写死会让「正常路径」用例假红，反而掩盖真正的安全问题。
     */
    private fun localHosts(): Set<String> = setOf(server.hostName.lowercase(), "127.0.0.1")

    /**
     * 造一份策略：只把「因为它是回环才被拒」这一档放开，其余仍走真实 WebUrlGuard。
     *
     * MockWebServer 只能监听 127.0.0.1，而 WebUrlGuard 正确地拒绝回环 ——
     * 不放这一档，这个文件里所有「正常路径」用例都发不出请求（它们以前不是失败，
     * 而是卡死在 takeRequest 上）。协议/凭据/长度这些规则仍由 WebUrlGuardTest 覆盖。
     */
    private fun policy(
        allowlist: Set<String>,
        maxResponseBytes: Long = SandboxHttpPolicy.MAX_RESPONSE_BYTES,
    ) = SandboxHttpPolicy(
        allowlist = allowlist,
        maxResponseBytes = maxResponseBytes,
        guard = { raw ->
            val verdict = WebUrlGuard.check(raw)
            val rejected = verdict as? WebUrlGuard.Verdict.Rejected
            if (rejected?.reason == WebUrlGuard.Reason.PRIVATE_HOST) {
                val parsed = raw.trim().toHttpUrlOrNull()
                if (parsed != null) WebUrlGuard.Verdict.Ok(parsed) else verdict
            } else {
                verdict
            }
        },
    )

    private fun fetcher(vararg hosts: String) = SandboxHttpFetcher(policy(hosts.toSet() + localHosts()), client = loopbackClient())

    private fun url(path: String) = server.url(path).toString()

    /**
     * 生产默认客户端挂 [com.dhhxfggg.pjm.domain.ai.search.PublicOnlyDns] 只解析公网地址；
     * MockWebServer 只能监听 127.0.0.1，测试用显式注入回环解析的客户端放行本地服务，
     * 与同一测试中放开 WebUrlGuard 回环规则是同一目的。严格 DNS 行为由 PublicOnlyDnsTest 覆盖。
     */
    private fun loopbackClient(): OkHttpClient =
        OkHttpClient
            .Builder()
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        if (hostname == "127.0.0.1" || hostname.equals("localhost", ignoreCase = true)) {
                            listOf(InetAddress.getByName("127.0.0.1"))
                        } else {
                            Dns.SYSTEM.lookup(hostname)
                        }
                },
            ).build()

    @Test
    fun fetchesBodyAndStatus() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("hello"))
        val outcome = runBlocking { fetcher("127.0.0.1").fetch(url("/x")) }
        assertTrue("outcome=" + outcome, outcome is SandboxHttpFetcher.Outcome.Ok)
        val ok = outcome as SandboxHttpFetcher.Outcome.Ok
        assertEquals(200, ok.status)
        assertEquals("hello", ok.body)
    }

    /**
     * 关键安全用例：公网地址 302 到内网必须被拦住。
     *
     * 如果交给 OkHttp 自动跳转，这一跳会直接打内网 —— 白名单形同虚设。
     */
    @Test
    fun redirectToPrivateHostIsBlocked() {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "http://192.168.1.1/steal"),
        )
        val outcome = runBlocking { fetcher("127.0.0.1").fetch(url("/start")) }
        assertTrue("跳转到内网必须被拒，实际 " + outcome, outcome is SandboxHttpFetcher.Outcome.Failed)
    }

    @Test
    fun redirectToDisallowedHostIsBlocked() {
        server.enqueue(
            MockResponse()
                .setResponseCode(301)
                .setHeader("Location", "https://evil.example/x"),
        )
        val outcome = runBlocking { fetcher("127.0.0.1").fetch(url("/start")) }
        assertTrue("跳转到未授权主机必须被拒", outcome is SandboxHttpFetcher.Outcome.Failed)
    }

    @Test
    fun redirectLoopIsCapped() {
        // 永远 302 回自己：必须靠 maxRedirects 收口，不能无限跟
        repeat(10) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "/loop"),
            )
        }
        val outcome = runBlocking { fetcher("127.0.0.1").fetch(url("/loop")) }
        assertTrue("重定向循环必须被限次，实际 " + outcome, outcome is SandboxHttpFetcher.Outcome.Failed)
    }

    @Test
    fun responseOverLimitIsRejected() {
        val big = "x".repeat(5000)
        server.enqueue(MockResponse().setResponseCode(200).setBody(big))
        val tight =
            SandboxHttpFetcher(
                policy(localHosts(), maxResponseBytes = 100),
                client = loopbackClient(),
            )
        val outcome = runBlocking { tight.fetch(url("/big")) }
        assertTrue("超限响应必须被拒，实际 " + outcome, outcome is SandboxHttpFetcher.Outcome.Failed)
    }

    @Test
    fun disallowedHostNeverReachesNetwork() {
        val outcome = runBlocking { fetcher("127.0.0.1").fetch("https://evil.example/x") }
        assertTrue(outcome is SandboxHttpFetcher.Outcome.Failed)
        assertEquals("不该发出任何请求", 0, server.requestCount)
    }

    /**
     * 占位符必须被换成真实凭据。
     *
     * 用一个假的 CredentialStore 子类注入固定明文：真正的 KeyStore 在 JVM 里不可用，
     * 但「替换确实发生」这件事与密钥库无关，必须能测。
     */
    @Test
    fun placeholderIsReplacedWithRealCredential() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        val creds =
            object : com.dhhxfggg.pjm.domain.sandbox.CredentialSource {
                override fun reveal(host: String): String? = "REAL-SECRET"
            }
        val f =
            SandboxHttpFetcher(
                policy = policy(localHosts()),
                credentials = creds,
                credentialScope = localHosts(),
                credentialTransportGuard = { true },
                client = loopbackClient(),
            )
        runBlocking {
            f.fetch(
                url("/x"),
                headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
            )
        }
        val recorded =
            (server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS) ?: error("请求没有到达 MockWebServer（10 秒内）—— 抓取逻辑在发请求之前就返回了"))
        assertEquals("REAL-SECRET", recorded.getHeader("Authorization"))
    }

    /**
     * 关键安全用例：占位符只在**整体相等**时替换。
     *
     * 若做子串替换，脚本可以用拼接把凭据嵌进 URL 或响应体带出去。
     */
    @Test
    fun placeholderIsNotSubstitutedInsideLargerValue() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        val creds =
            object : com.dhhxfggg.pjm.domain.sandbox.CredentialSource {
                override fun reveal(host: String): String? = "REAL-SECRET"
            }
        val f =
            SandboxHttpFetcher(
                policy = policy(localHosts()),
                credentials = creds,
                credentialScope = localHosts(),
                credentialTransportGuard = { true },
                client = loopbackClient(),
            )
        val smuggled = "x" + SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER + "y"
        runBlocking { f.fetch(url("/x"), headers = mapOf("Authorization" to smuggled)) }
        val recorded =
            (server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS) ?: error("请求没有到达 MockWebServer（10 秒内）—— 抓取逻辑在发请求之前就返回了"))
        assertEquals("拼接的占位符不得被替换", smuggled, recorded.getHeader("Authorization"))
    }

    /** 没配凭据时保持原样，脚本会收到 401 自己处理。 */
    @Test
    fun placeholderStaysLiteralWhenNoCredentialConfigured() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("no"))
        val f = fetcher()
        runBlocking {
            f.fetch(
                url("/x"),
                headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
            )
        }
        val recorded =
            (server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS) ?: error("请求没有到达 MockWebServer（10 秒内）—— 抓取逻辑在发请求之前就返回了"))
        assertEquals(
            "没配凭据时不得伪造",
            SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER,
            recorded.getHeader("Authorization"),
        )
    }

    /**
     * 关键隔离用例：主机在白名单里，但**没在 credentialScope 里声明**，不得注入凭据。
     *
     * 少了这层，一个只需读公开接口的插件就能顺手拿走同域的登录态。
     */
    @Test
    fun credentialNotInjectedForHostOutsideScope() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        val creds =
            object : com.dhhxfggg.pjm.domain.sandbox.CredentialSource {
                override fun reveal(host: String): String? = "REAL-SECRET"
            }
        val f =
            SandboxHttpFetcher(
                policy = policy(localHosts()),
                credentials = creds,
                // 刻意留空：能访问，但不许用凭据
                credentialScope = emptySet(),
                credentialTransportGuard = { true },
                client = loopbackClient(),
            )
        runBlocking {
            f.fetch(
                url("/x"),
                headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
            )
        }
        val recorded =
            (server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS) ?: error("请求没有到达 MockWebServer（10 秒内）—— 抓取逻辑在发请求之前就返回了"))
        assertEquals(
            "未声明 credentialScope 时不得注入",
            SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER,
            recorded.getHeader("Authorization"),
        )
    }

    /** 凭据绝不允许走明文 HTTP：默认生产守卫必须拒绝，且请求不能到达服务端。 */
    @Test
    fun credentialIsNeverSentOverPlainHttpByDefault() {
        val creds =
            object : com.dhhxfggg.pjm.domain.sandbox.CredentialSource {
                override fun reveal(host: String): String? = "REAL-SECRET"
            }
        val f =
            SandboxHttpFetcher(
                policy = policy(localHosts()),
                credentials = creds,
                credentialScope = localHosts(),
                client = loopbackClient(),
            )
        val outcome =
            runBlocking {
                f.fetch(
                    url("/x"),
                    headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
                )
            }
        assertTrue("明文携带凭据必须被拒，实际 $outcome", outcome is SandboxHttpFetcher.Outcome.Failed)
        assertEquals("被拒绝的明文凭据请求不得离开宿主", 0, server.requestCount)
    }

    /** HTTPS 请求被重定向到 HTTP 同主机时，下一跳带凭据的请求必须被拦截，且真实凭据不落地明文连接。 */
    @Test
    fun credentialIsNotForwardedAcrossHttpsToHttpRedirect() {
        val creds =
            object : com.dhhxfggg.pjm.domain.sandbox.CredentialSource {
                override fun reveal(host: String): String? = "REAL-SECRET"
            }
        // MockWebServer 只监听明文回环：用仅测试可见的传输改写把 https 换成到本地
        // MockWebServer 的 http 传输。策略层与传输守卫看到的仍是原始 https URL。
        val f =
            SandboxHttpFetcher(
                policy = policy(localHosts()),
                credentials = creds,
                credentialScope = localHosts(),
                credentialTransportGuard = { url -> url.isHttps },
                transportOverrideForTest = { url -> url.newBuilder().scheme("http").build() },
                client = loopbackClient(),
            )
        val first = url("/start").replace("http://", "https://")
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", url("/downgrade")),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("should not be reached"))
        val outcome =
            runBlocking {
                f.fetch(
                    first,
                    headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
                )
            }
        assertTrue("HTTPS→HTTP 降级必须被拒绝，实际 $outcome", outcome is SandboxHttpFetcher.Outcome.Failed)
        assertEquals("降级后的明文请求不得到达服务端", 1, server.requestCount)
        val firstHop = server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("首跳 HTTPS 正常注入凭据", "REAL-SECRET", firstHop?.getHeader("Authorization"))
    }

    /**
     * 墙钟预算必须掐断阻塞在 socket 上的 OkHttp 调用，而不是把 CancellationException
     * 抛回 JNI。MockWebServer 用 NO_RESPONSE 制造一个连上后永不回头的读。
     */
    @Test
    fun timeoutCancelsHangingReadAndReturnsFailed() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val f = fetcher("127.0.0.1")
        val started = System.currentTimeMillis()
        val outcome =
            runBlocking {
                f.fetch(
                    url("/hang"),
                    timeoutMs = 150,
                )
            }
        val elapsed = System.currentTimeMillis() - started
        assertTrue("超时必须返回 Failed，实际 " + outcome, outcome is SandboxHttpFetcher.Outcome.Failed)
        assertTrue("超时必须及时返回，实际 " + elapsed + "ms", elapsed < 2_000)
        assertEquals("必须真的发出请求", 1, server.requestCount)
    }

    /** 默认凭据传输守卫必须同时要求 HTTPS 与 443 端口，防止凭据发往同主机的非标准 HTTPS 端口。 */
    @Test
    fun credentialIsRejectedOnNonDefaultHttpsPortByDefault() {
        val creds =
            object : com.dhhxfggg.pjm.domain.sandbox.CredentialSource {
                override fun reveal(host: String): String? = "REAL-SECRET"
            }
        // 不显式传 credentialTransportGuard，直接验证生产默认值；逻辑 URL 为 https 8443，
        // 传输层映射到本地 MockWebServer，使旧默认守卫（只看 isHttps）会真实放行并发包。
        val f =
            SandboxHttpFetcher(
                policy = policy(setOf("example.test")),
                credentials = creds,
                credentialScope = setOf("example.test"),
                transportOverrideForTest = { logical -> server.url(logical.encodedPath) },
                client = loopbackClient(),
            )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        val outcome =
            runBlocking {
                f.fetch(
                    "https://example.test:8443/x",
                    headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
                )
            }
        assertTrue("默认凭据守卫必须拒绝非 443 端口，实际 $outcome", outcome is SandboxHttpFetcher.Outcome.Failed)
        assertEquals("非 443 端口的凭据请求不得离开宿主", 0, server.requestCount)
    }

    /** 带凭据占位符的请求被 302 到不同源（不同主机）时，即使目标也在白名单与 credentialScope 内也不得发第二跳。 */
    @Test
    fun credentialIsNotForwardedAcrossCrossOriginRedirect() {
        val creds =
            object : com.dhhxfggg.pjm.domain.sandbox.CredentialSource {
                override fun reveal(host: String): String? = "REAL-SECRET"
            }
        val f =
            SandboxHttpFetcher(
                policy = policy(setOf("host-a.test", "host-b.test")),
                credentials = creds,
                credentialScope = setOf("host-a.test", "host-b.test"),
                credentialTransportGuard = { true },
                transportOverrideForTest = { logical -> server.url(logical.encodedPath) },
                client = loopbackClient(),
            )
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "https://host-b.test/step"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("should not be reached"))
        val outcome =
            runBlocking {
                f.fetch(
                    "https://host-a.test/start",
                    headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
                )
            }
        assertTrue("跨源重定向携带凭据必须被拒，实际 $outcome", outcome is SandboxHttpFetcher.Outcome.Failed)
        assertEquals("跨源第二跳发出前必须被拦下", 1, server.requestCount)
        val firstHop = server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("首跳同源凭据仍正常注入", "REAL-SECRET", firstHop?.getHeader("Authorization"))
    }

    @Test
    fun defaultClientUsesPublicOnlyDns() {
        assertTrue(SandboxHttpFetcher.defaultClient().dns is PublicOnlyDns)
    }
}
