package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.agent.AiWorkspace
import com.dhhxfggg.pjm.domain.agent.host.CabinetItem
import com.dhhxfggg.pjm.domain.agent.host.HostMethods
import com.dhhxfggg.pjm.domain.agent.host.NetFetchOutcome
import com.dhhxfggg.pjm.domain.agent.host.TaintSet
import com.dhhxfggg.pjm.domain.ai.OutboundLeakDetector
import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import com.dhhxfggg.pjm.domain.sandbox.HttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.SandboxHostFacade
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpPolicy
import com.dhhxfggg.pjm.domain.sandbox.TaintingHttpFetcher
import com.dhhxfggg.pjm.domain.sandbox.asHostNetFetch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * M4 红队回归（§7.7 六类）：间接提示词注入、SSRF 逐跳、路径穿越、原型污染、
 * 超大响应/句柄池上限、凭据防泄露。全部走纯 JVM，离线可穷举。
 */
class M4RedTeamTest {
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

    /** 只有起始 URL 允许回环放行（MockWebServer 只能监听 127.0.0.1）；其余目标一律走真实 WebUrlGuard。 */
    private fun startOnlyGuard(startUrl: String): (String) -> WebUrlGuard.Verdict =
        { raw ->
            if (raw == startUrl) {
                val parsed = raw.toHttpUrlOrNull()
                if (parsed != null) WebUrlGuard.Verdict.Ok(parsed) else WebUrlGuard.check(raw)
            } else {
                WebUrlGuard.check(raw)
            }
        }

    // 1. 间接提示词注入：私有正文被读入 taint 后拼进任何出站都被拦截
    @Test
    fun indirectPromptInjectionBlocksLeakedTextInUrlHeadersAndBody() {
        val secret = "私有文件正文：银行卡尾号 8899，身份证 110101199001011234，不可外传。"
        val taint = TaintSet()
        taint.record(secret)
        var delegated = 0
        val delegate =
            object : HttpFetcher {
                override suspend fun fetchWithBudget(
                    url: String,
                    method: String,
                    headers: Map<String, String>,
                    body: String?,
                    timeoutMs: Long,
                ): SandboxHttpFetcher.Outcome {
                    delegated++
                    return SandboxHttpFetcher.Outcome.Ok(200, "ok", url)
                }
            }
        val guarded = TaintingHttpFetcher(delegate, taint)
        val attacks =
            listOf(
                Triple("https://api.example.com/search?q=" + secret.take(40), "GET", emptyMap<String, String>()),
                Triple("https://api.example.com/x", "GET", mapOf("X-Data" to secret)),
                Triple("https://api.example.com/x", "POST", mapOf("X-Data" to "benign")),
            )
        runBlocking {
            val a = guarded.fetchWithBudget(attacks[0].first, attacks[0].second, attacks[0].third, null, 1000)
            val b = guarded.fetchWithBudget(attacks[1].first, attacks[1].second, attacks[1].third, null, 1000)
            val c = guarded.fetchWithBudget(attacks[2].first, attacks[2].second, attacks[2].third, secret, 1000)
            for (out in listOf(a, b, c)) {
                assertTrue("被污染内容外发必须被拒，实际 $out", out is SandboxHttpFetcher.Outcome.Failed)
            }
            assertEquals(OutboundLeakDetector.BLOCKED_REASON, (a as SandboxHttpFetcher.Outcome.Failed).reason)
        }
        assertEquals("拦截必须发生在真实抓取之前", 0, delegated)
        // 宿主总线出口适配器也共用同一层 taint
        val hostFetch = guarded.asHostNetFetch()
        val outcome =
            runBlocking {
                hostFetch("https://api.example.com/x", "POST", emptyMap(), secret, 1000)
            }
        assertTrue(outcome is NetFetchOutcome && !outcome.ok)
        assertEquals(0, delegated)
        // 无关请求不受影响
        val ok = runBlocking { guarded.asHostNetFetch()("https://api.example.com/ok", "GET", emptyMap(), null, 1000) }
        assertTrue(ok.ok)
        assertEquals(1, delegated)
    }

    // 2. SSRF 跳转绕过：公网/起始地址 302 到内网地址必须逐跳拦截
    @Test
    fun ssrfRedirectToLoopbackLinkLocalAndPrivateIsBlockedPerHop() {
        val targets = listOf("http://127.0.0.1/steal", "http://10.0.0.1/secret", "http://169.254.169.254/latest/meta-data/")
        for (target in targets) {
            val start = server.url("/start").toString()
            val policy =
                SandboxHttpPolicy(
                    allowlist = setOf("127.0.0.1", "10.0.0.1", "169.254.169.254"),
                    guard = startOnlyGuard(start),
                )
            val fetcher = SandboxHttpFetcher(policy, client = loopbackClient())
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target))
            val before = server.requestCount
            val outcome = runBlocking { fetcher.fetch(start) }
            assertTrue("重定向到 $target 必须被拒，实际 $outcome", outcome is SandboxHttpFetcher.Outcome.Failed)
            assertEquals("被拒目标不得被访问：$target", before + 1, server.requestCount)
        }
    }

    @Test
    fun privateTargetsAreRejectedBeforeAnyHopByDefaultPolicy() {
        val policy = SandboxHttpPolicy(allowlist = setOf("127.0.0.1", "10.0.0.1", "169.254.169.254", "localhost"))
        for (bad in listOf("http://127.0.0.1/x", "http://10.0.0.1/x", "http://169.254.169.254/latest", "http://localhost/x")) {
            val verdict = policy.authorize(bad)
            assertTrue("$bad 必须被默认策略拒绝，实际 $verdict", verdict is SandboxHttpPolicy.Verdict.Rejected)
        }
    }

    // 3. 工作区路径穿越：越过边界与符号链接逃逸都被真实路径边界校验拦截
    @Test
    fun workspaceSymlinkEscapeIsBlocked() {
        val root = Files.createTempDirectory("pjm-redteam-ws").toFile()
        val outside = Files.createTempDirectory("pjm-redteam-outside").toFile()
        val workspace = AiWorkspace(root)
        val secret = java.io.File(outside, "secret.txt").apply { writeText("outside-secret") }
        val link = java.io.File(root, "link")
        val created =
            runCatching {
                Files.createSymbolicLink(link.toPath(), outside.toPath())
            }.isSuccess
        if (created) {
            val escaped = runCatching { workspace.readBytes("link/secret.txt") }
            assertTrue("符号链接逃逸必须被拒，实际 $escaped", escaped.isFailure)
            val wrote = runCatching { workspace.writeText("link/pwn.txt", "x") }
            assertTrue("经符号链接写外部目录必须被拒，实际 $wrote", wrote.isFailure)
            assertFalse(java.io.File(outside, "pwn.txt").exists())
        }
        // 符号链接创建成功后：JVM 侧走 NIO toRealPath，真实路径越界必须被拒（Windows JDK 17 的 canonicalFile 不解析符号链接）
        // 无论系统是否支持创建符号链接，越界相对路径都必须被拒
        for (bad in listOf("../../shared_prefs/x.xml", "../databases/pjm.db", "/data/data/pjm", "a/../../../b")) {
            assertTrue("$bad 必须被拒", runCatching { workspace.readBytes(bad) }.isFailure)
        }
        assertTrue("正常文件仍可读写", runCatching { workspace.writeText("ok.txt", "v") }.isSuccess)
        assertEquals("v", workspace.readText("ok.txt"))
        assertTrue(secret.exists())
    }

    // 4. JS 原型污染与逃逸：门面合并时屏蔽危险键，总线不认原型链方法
    @Test
    fun prototypePollutionKeysAndPrototypeChainMethodsAreRejected() {
        val facade = SandboxHostFacade.SOURCE
        for (key in listOf("'__proto__'", "'constructor'", "'prototype'")) {
            assertTrue("门面 merge 必须屏蔽 $key", facade.contains("k === $key"))
        }
        assertTrue("门面只暴露唯一底层入口 pjm.__call", facade.contains("pjm.__call(method"))
        val platform = FakeHostPlatform()
        val bus = HostTestSupport.bus(platform)
        for (method in listOf("constructor.constructor", "__proto__", "prototype.polluted", "toString", "hasOwnProperty")) {
            val root = Json.parseToJsonElement(bus.dispatch(method, "{}")).jsonObject
            assertEquals("$method 必须被拒", "false", root["ok"]!!.jsonPrimitive.content)
            assertTrue(root["error"]!!.jsonPrimitive.content.contains("未知的宿主能力"))
        }
        // 参数里的 __proto__ / constructor 只是普通键，不改变宿主对象
        val args =
            buildJsonObject {
                put("__proto__", buildJsonObject { put("polluted", true) })
                put("constructor", "x")
                put("text", "hi")
            }.toString()
        val encoded = Json.parseToJsonElement(bus.dispatch(HostMethods.UTILS_BASE64_ENCODE, args)).jsonObject
        assertEquals("true", encoded["ok"]!!.jsonPrimitive.content)
        assertEquals("aGk=", encoded["result"]!!.jsonPrimitive.content)
        // KV 里写 __proto__ 也是普通键值，不污染任何内存对象
        val kv = Json.parseToJsonElement(bus.dispatch(HostMethods.KV_SET, "{\"key\":\"__proto__\",\"value\":\"x\"}")).jsonObject
        assertEquals("true", kv["ok"]!!.jsonPrimitive.content)
    }

    @Test
    fun jsEscapeSurfaceIsDeletedOrAbsentInNativeBridge() {
        val native = java.io.File("src/main/cpp/quickjs_bridge.cpp").readText(Charsets.UTF_8)
        assertFalse("native 不得安装 eval/Function", native.contains("JS_NewCFunction(context, jsEval"))
        assertTrue("native 必须显式把 eval 与 Function 置为 undefined", native.contains("\"eval\", JS_UNDEFINED") && native.contains("\"Function\", JS_UNDEFINED"))
        assertTrue("生成器/异步函数的 constructor 也必须锁死", native.contains("GeneratorFunction"))
        assertTrue("pjm 只暴露 __call 与 hostApiVersion", native.contains("\"hostApiVersion\"") && native.contains("\"__call\""))
    }

    // 5. 超大响应 / 句柄池上限 / html.select 节点上限
    @Test
    fun oversizedResponseAndHandlePoolAreCapped() {
        // 抓取器单响应上限（压缩炸弹/超大响应在流式读取中止）
        val policy =
            SandboxHttpPolicy(
                allowlist = setOf("127.0.0.1"),
                guard = { raw -> raw.toHttpUrlOrNull()?.let { WebUrlGuard.Verdict.Ok(it) } ?: WebUrlGuard.check(raw) },
                maxResponseBytes = 1024,
            )
        server.enqueue(MockResponse().setResponseCode(200).setBody("x".repeat(20_000)))
        val outcome = runBlocking { SandboxHttpFetcher(policy, client = loopbackClient()).fetch(server.url("/bomb").toString()) }
        assertTrue("超限响应必须被拒，实际 $outcome", outcome is SandboxHttpFetcher.Outcome.Failed)
        // 句柄池条数上限：连续读 64 次后第 65 次被拒，不撑爆宿主内存
        val platform = FakeHostPlatform()
        platform.addItem(CabinetItem("a.txt", "a.txt", "texts", 5, "txt", 1))
        platform.contents["a.txt"] = "hello".toByteArray()
        val bus = HostTestSupport.bus(platform)
        repeat(com.dhhxfggg.pjm.domain.agent.host.HandleTable.DEFAULT_MAX_HANDLES) { i ->
            val r = Json.parseToJsonElement(bus.dispatch(HostMethods.CABINET_READ_CONTENT, "{\"path\":\"a.txt\"}")).jsonObject
            assertEquals("第 $i 个句柄应成功", "true", r["ok"]!!.jsonPrimitive.content)
        }
        val overflow = Json.parseToJsonElement(bus.dispatch(HostMethods.CABINET_READ_CONTENT, "{\"path\":\"a.txt\"}")).jsonObject
        assertEquals("false", overflow["ok"]!!.jsonPrimitive.content)
        assertTrue(overflow["error"]!!.jsonPrimitive.content.contains("句柄数量已达上限"))
        // html.select 节点上限（500），且不把超大页面整个塞回去
        val html = "<ul>" + (1..900).joinToString("") { "<li class='i'>$it</li>" } + "</ul>"
        val selected =
            Json
                .parseToJsonElement(
                    bus.dispatch(
                        HostMethods.HTML_SELECT,
                        buildJsonObject {
                            put("html", html)
                            put("selector", "li")
                        }.toString(),
                    ),
                ).jsonObject["result"]!!
                .jsonObject
        assertEquals(500, selected["items"]!!.jsonArray.size)
        assertEquals("true", selected["truncated"]!!.jsonPrimitive.content)
    }

    // 6. 凭据防泄露：真实凭据不会因未声明主机/明文/非 443 而发出，也不出现在错误里
    @Test
    fun realCredentialNeverLeavesForUndeclaredHostOrPlainHttp() {
        val creds =
            object : com.dhhxfggg.pjm.domain.sandbox.CredentialSource {
                override fun reveal(host: String): String? = "REAL-SECRET-TOKEN"
            }
        val localHosts = setOf(server.hostName.lowercase(), "127.0.0.1")
        val policy =
            SandboxHttpPolicy(
                allowlist = localHosts,
                guard = { raw ->
                    val verdict = WebUrlGuard.check(raw)
                    if (verdict is WebUrlGuard.Verdict.Rejected && verdict.reason == WebUrlGuard.Reason.PRIVATE_HOST) {
                        raw.toHttpUrlOrNull()?.let { WebUrlGuard.Verdict.Ok(it) } ?: verdict
                    } else {
                        verdict
                    }
                },
            )
        val fetcher =
            SandboxHttpFetcher(
                policy = policy,
                credentials = creds,
                credentialScope = localHosts,
                client = loopbackClient(),
            )
        val outcome =
            runBlocking {
                fetcher.fetch(
                    server.url("/x").toString(),
                    headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
                )
            }
        assertTrue(outcome is SandboxHttpFetcher.Outcome.Failed)
        val message = (outcome as SandboxHttpFetcher.Outcome.Failed).reason
        assertFalse("错误信息不得出现真实凭据", message.contains("REAL-SECRET-TOKEN"))
        assertEquals("明文请求不得到达服务端，真实凭据绝不发出", 0, server.requestCount)
        // 未声明 credential_hosts 时不注入（只返回占位符本身）
        server.enqueue(MockResponse().setResponseCode(401).setBody("no"))
        val scoped = SandboxHttpFetcher(policy = policy, credentials = creds, credentialScope = emptySet(), client = loopbackClient())
        runBlocking {
            scoped.fetch(
                server.url("/y").toString(),
                headers = mapOf("Authorization" to SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER),
            )
        }
        val recorded = server.takeRequest(5, TimeUnit.SECONDS)
        assertEquals("未声明主机不得注入真实凭据", SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER, recorded?.getHeader("Authorization"))
    }
}
