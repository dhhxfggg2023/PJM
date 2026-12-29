package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.DirectPageFetch
import com.dhhxfggg.pjm.domain.ai.search.PageFetch
import com.dhhxfggg.pjm.domain.ai.search.PublicOnlyDns
import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import com.dhhxfggg.pjm.domain.net.DownloadFailure
import com.dhhxfggg.pjm.domain.net.DownloadRequest
import com.dhhxfggg.pjm.domain.net.DownloadResult
import com.dhhxfggg.pjm.domain.net.SegmentedDownloader
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpPolicy
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * S19b：PublicOnlyDns 防 DNS rebinding。
 *
 * WebUrlGuard 只检查 URL 字面量主机是否内网；域名在真正建连时被 DNS 解析到 127.0.0.1 / 10.x /
 * 169.254.169.254 / IPv6 映射回环等私网地址仍能绕过入口检查。OkHttp 的 Dns 回调发生在建连前，
 * 在这一点拒绝任何解析结果包含私网地址的答案（混合答案整体拒绝），可封堵 rebinding 与指向内网的别名。
 */
class PublicOnlyDnsTest {
    @get:Rule
    val temp = TemporaryFolder()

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

    private fun ipv4(vararg octets: Int): InetAddress = InetAddress.getByAddress("test", ByteArray(octets.size) { octets[it].toByte() })

    private fun ipv6(vararg bytes: Int): InetAddress = InetAddress.getByAddress("test", ByteArray(bytes.size) { bytes[it].toByte() })

    private fun dnsReturning(vararg addresses: InetAddress): Dns =
        object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = addresses.toList()
        }

    private fun assertRejected(
        name: String,
        dns: Dns,
    ) {
        try {
            dns.lookup("rebind.example")
            throw AssertionError("应拒绝 $name 的解析结果")
        } catch (expected: UnknownHostException) {
            // 预期：UnknownHostException（OkHttp 回退为网络错误）
        }
    }

    @Test
    fun publicAddressesPassThroughInOrder() {
        val publicV4 = ipv4(93, 184, 216, 34)
        val publicV6 = ipv6(0x26, 0x06, 0x28, 0x00, 0x02, 0x20, 0x00, 0x01, 0x02, 0x48, 0x18, 0x93, 0x25, 0xc8, 0x19, 0x46)
        val dns = PublicOnlyDns(dnsReturning(publicV4, publicV6))
        assertEquals(listOf(publicV4, publicV6), dns.lookup("example.com"))
    }

    @Test
    fun anyPrivateOrSpecialAddressInAnswerRejectsWholeLookup() {
        val privateAddresses =
            listOf(
                "loopback v4" to ipv4(127, 0, 0, 1),
                "rfc1918 10/8" to ipv4(10, 0, 0, 1),
                "rfc1918 172.16/12" to ipv4(172, 16, 0, 1),
                "rfc1918 192.168/16" to ipv4(192, 168, 1, 1),
                "link-local metadata" to ipv4(169, 254, 169, 254),
                "cgnat" to ipv4(100, 64, 0, 1),
                "unspecified v4" to ipv4(0, 0, 0, 0),
                "ipv6 loopback" to ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
                "ipv6 link-local" to ipv6(0xfe, 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
                "ipv6 unique-local" to ipv6(0xfd, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
                "ipv4-mapped loopback" to ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 127, 0, 0, 1),
                "ipv4-translated loopback" to ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 0, 0, 127, 0, 0, 1),
            )
        for ((name, address) in privateAddresses) {
            assertRejected(name, PublicOnlyDns(dnsReturning(address)))
        }
    }

    @Test
    fun mixedPublicAndPrivateAnswersAreRejectedAsAWhole() {
        val dns = PublicOnlyDns(dnsReturning(ipv4(93, 184, 216, 34), ipv4(127, 0, 0, 1)))
        assertRejected("公网+回环混合答案", dns)
    }

    @Test
    fun directPageFetchBlocksRebindingDomainBeforeConnecting() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("<html><body>secret</body></html>"))
            val target = "http://rebind.example:${server.port}/page".toHttpUrl()
            assertTrue("WebUrlGuard 对字面量域名应放行（它看不到 DNS 答案）", WebUrlGuard.check(target.toString()) is WebUrlGuard.Verdict.Ok)
            val rebindingDns = PublicOnlyDns(dnsReturning(ipv4(127, 0, 0, 1)))
            val client =
                OkHttpClient
                    .Builder()
                    .followRedirects(false)
                    .dns(rebindingDns)
                    .build()
            val result = DirectPageFetch.get(client, target)
            assertTrue("解析到回环必须失败，实际 $result", result is PageFetch.Failure && result.reason == PageFetch.Failure.Reason.NETWORK)
            assertEquals("必须在建连前拒绝，不能真的打到本地服务", 0, server.requestCount)
        }

    @Test
    fun segmentedDownloaderBlocksRebindingDomainBeforeConnecting() =
        runBlocking {
            val target = File(temp.root, "rebind.bin")
            val rebindingDns = PublicOnlyDns(dnsReturning(ipv4(127, 0, 0, 1)))
            val client =
                OkHttpClient
                    .Builder()
                    .followRedirects(false)
                    .dns(rebindingDns)
                    .build()
            val downloader = SegmentedDownloader(client = client)
            val result = downloader.download(DownloadRequest("http://rebind.example:${server.port}/a.bin", target))
            assertTrue("解析到回环必须失败，实际 $result", result is DownloadResult.Failure && result.reason == DownloadFailure.NETWORK)
            assertEquals("不得触达本地服务", 0, server.requestCount)
        }

    @Test
    fun sandboxFetcherBlocksRebindingDomainEvenWhenHostIsAllowlisted() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("secret"))
            val policy = SandboxHttpPolicy(allowlist = setOf("rebind.example"))
            val client = OkHttpClient.Builder().dns(PublicOnlyDns(dnsReturning(ipv4(127, 0, 0, 1)))).build()
            val fetcher = SandboxHttpFetcher(policy = policy, client = client)
            val outcome = fetcher.fetch("http://rebind.example:${server.port}/x")
            assertTrue("解析到回环必须失败，实际 $outcome", outcome is SandboxHttpFetcher.Outcome.Failed)
            assertEquals("不得触达本地服务", 0, server.requestCount)
        }

    @Test
    fun productionClientsAreWiredWithPublicOnlyDns() {
        val pageFetcher = File("src/main/java/com/dhhxfggg/pjm/domain/ai/search/PageFetcher.kt").readText(Charsets.UTF_8)
        val downloader = File("src/main/java/com/dhhxfggg/pjm/domain/net/SegmentedDownloader.kt").readText(Charsets.UTF_8)
        val sandbox = File("src/main/java/com/dhhxfggg/pjm/domain/sandbox/SandboxHttpFetcher.kt").readText(Charsets.UTF_8)
        assertTrue("PageFetcher 默认 OkHttpClient 必须挂 PublicOnlyDns", pageFetcher.contains(".dns(PublicOnlyDns("))
        assertTrue("SegmentedDownloader 默认 OkHttpClient 必须挂 PublicOnlyDns", downloader.contains(".dns(PublicOnlyDns("))
        assertTrue("SandboxHttpFetcher 默认 OkHttpClient 必须挂 PublicOnlyDns", sandbox.contains(".dns(PublicOnlyDns("))
        assertTrue("WebUrlGuard 的地址分类必须可被 PublicOnlyDns 复用", File("../core/domain/src/main/kotlin/com/dhhxfggg/pjm/domain/ai/search/WebUrlGuard.kt").readText(Charsets.UTF_8).contains("fun isPrivateAddress"))
    }
}
