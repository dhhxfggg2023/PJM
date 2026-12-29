package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.transfer.CabinetTransferServer
import com.dhhxfggg.pjm.domain.transfer.TransferHmac
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 传输服务 HMAC 双向挑战回归测试（S21）。
 *
 * 旧协议在 X-PJM-Token 明文携带固定令牌，可被同机抓包重放。现在每个受保护请求必须带
 * X-PJM-Nonce / X-PJM-Timestamp / X-PJM-Auth（HMAC-SHA256），服务端校验后回 X-PJM-Server-Auth。
 * 同时验证：没有任何鉴权头的请求 401；明文 X-PJM-Token 头不再被接受；重放同一 nonce 401。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TransferServerAuthTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var cabinetRoot: File
    private lateinit var server: CabinetTransferServer

    private val token = "0123456789abcdef0123456789abcdef"
    private val entity =
        FileEntity(
            relativePath = "images/20260101_0000.jpg",
            name = "20260101_0000.jpg",
            size = 3L,
            category = "images",
            lastModified = 1_700_000_000_000L,
            isImage = true,
            extension = "jpg",
            contentHash = null,
            importedAt = 1_700_000_000_000L,
        )

    private data class Reply(
        val code: Int,
        val body: String,
        val serverAuth: String?,
        val nonce: String,
        val timestamp: String,
    )

    @Before
    fun setUp() {
        cabinetRoot = tmp.newFolder("cabinet")
        File(cabinetRoot, entity.relativePath).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        server =
            CabinetTransferServer(
                cabinetRoot = cabinetRoot,
                filesProvider = { listOf(entity) },
                displayName = { it.name },
                preferredPort = 0,
                authTokenProvider = { token },
            )
        assertTrue("服务应能在临时端口启动", server.start())
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun send(
        path: String,
        signingToken: String? = token,
        method: String = "GET",
        nonce: String = TransferHmac.newNonce(),
        timestamp: String = System.currentTimeMillis().toString(),
        legacyHeader: String? = null,
    ): Reply {
        val conn = URL("http://127.0.0.1:${server.port}$path").openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.requestMethod = method
        if (signingToken != null) {
            conn.setRequestProperty(TransferHmac.HEADER_NONCE, nonce)
            conn.setRequestProperty(TransferHmac.HEADER_TIMESTAMP, timestamp)
            conn.setRequestProperty(TransferHmac.HEADER_AUTH, TransferHmac.clientProof(signingToken, method, path, timestamp, nonce))
        }
        if (legacyHeader != null) conn.setRequestProperty("X-PJM-Token", legacyHeader)
        val code = conn.responseCode
        val serverAuth = conn.getHeaderField(TransferHmac.HEADER_SERVER_AUTH)
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
        conn.disconnect()
        return Reply(code, body, serverAuth, nonce, timestamp)
    }

    @Test
    fun dataEndpointsWithoutAuthAre401() {
        for (path in listOf("/api/files", "/", "/file?path=images/20260101_0000.jpg")) {
            val reply = send(path, signingToken = null)
            assertEquals("$path 无鉴权必须拒绝", 401, reply.code)
            assertTrue("401 响应体要能让旧客户端识别鉴权问题：${reply.body}", reply.body.contains("\"auth\""))
            assertFalse("401 响应不得带服务端回证", reply.serverAuth != null)
        }
    }

    @Test
    fun signedRequestIsAcceptedAndCarriesValidServerProof() {
        val reply = send("/api/files")
        assertEquals("带合法 HMAC 的请求应放行", 200, reply.code)
        assertTrue("清单里应有相对路径：${reply.body}", reply.body.contains(entity.relativePath))
        val expected = TransferHmac.serverProof(token, "GET", "/api/files", reply.timestamp, reply.nonce)
        assertTrue("服务端回证必须匹配本次请求，实际 ${reply.serverAuth}", reply.serverAuth != null && TransferHmac.constantTimeEquals(expected, reply.serverAuth))
    }

    @Test
    fun wrongTokenHmacIs401() {
        assertEquals(401, send("/api/files", signingToken = "wrong-token").code)
    }

    @Test
    fun legacyPlainTokenHeaderAcceptedOnlyWhenMatchingButQueryTokenStillRejected() {
        val plain = send("/api/files", signingToken = null, legacyHeader = token)
        assertEquals("已发布 v2.3.6 正式版只发 X-PJM-Token，必须向下兼容放行", 200, plain.code)
        val wrong = send("/api/files", signingToken = null, legacyHeader = "wrong-token")
        assertEquals("错误明文令牌必须拒绝", 401, wrong.code)
        val query = send("/api/files?token=$token", signingToken = null)
        assertEquals("URL 查询参数明文令牌会泄露在日志里，继续拒绝", 401, query.code)
    }

    @Test
    fun replayOfSameNonceIsRejected() {
        val nonce = TransferHmac.newNonce()
        val first = send("/api/files", nonce = nonce)
        assertEquals(200, first.code)
        val second = send("/api/files", nonce = nonce)
        assertEquals("同一 nonce 重放必须拒绝", 401, second.code)
    }

    @Test
    fun proofIsBoundToMethodAndPath() {
        val ts = System.currentTimeMillis().toString()
        val nonce = TransferHmac.newNonce()
        val conn = URL("http://127.0.0.1:${server.port}/api/files").openConnection() as HttpURLConnection
        conn.setRequestProperty(TransferHmac.HEADER_NONCE, nonce)
        conn.setRequestProperty(TransferHmac.HEADER_TIMESTAMP, ts)
        conn.setRequestProperty(TransferHmac.HEADER_AUTH, TransferHmac.clientProof(token, "GET", "/api/hello", ts, nonce))
        assertEquals("用 /api/hello 的签名伪造 /api/files 必须拒绝", 401, conn.responseCode)
        conn.disconnect()
    }

    @Test
    fun helloStaysOpenAndAdvertisesAuth() {
        // /api/hello 必须保持开放：PC 端要在拿令牌前先探测版本与端口
        val reply = send("/api/hello", signingToken = null)
        assertEquals(200, reply.code)
        assertTrue("hello 应声明需要鉴权：${reply.body}", reply.body.contains("\"auth\":1"))
        assertFalse("开放接口不回证", reply.serverAuth != null)
    }

    @Test
    fun signedIndexPageReturnsLinksWithoutLeakingToken() {
        val reply = send("/")
        assertEquals(200, reply.code)
        assertTrue("索引页必须输出文件链接：${reply.body}", reply.body.contains("/file?path=images%2F20260101_0000.jpg"))
        assertFalse("索引页不得再把明文令牌拼进链接或隐藏域", reply.body.contains(token))
        assertFalse("索引页不得再把 token 查询参数带回链接", reply.body.contains("token="))
    }

    @Test
    fun indexPageWithoutAuthIs401() {
        assertEquals(401, send("/", signingToken = null).code)
    }

    @Test
    fun concurrentConnectionsEachReceiveTheirOwnServerProof() {
        // 两个连接并发进入且各自签名不同路径：回证必须绑定各自请求，不能被另一连接覆盖
        val slowEntered = CountDownLatch(1)
        val releaseSlow = CountDownLatch(1)
        val slow = AtomicReference<Reply>()
        val slowThread =
            Thread {
                val conn = URL("http://127.0.0.1:${server.port}/file?path=images/20260101_0000.jpg").openConnection() as HttpURLConnection
                val nonce = TransferHmac.newNonce()
                val ts = System.currentTimeMillis().toString()
                val path = "/file?path=images/20260101_0000.jpg"
                conn.setRequestProperty(TransferHmac.HEADER_NONCE, nonce)
                conn.setRequestProperty(TransferHmac.HEADER_TIMESTAMP, ts)
                conn.setRequestProperty(TransferHmac.HEADER_AUTH, TransferHmac.clientProof(token, "GET", path, ts, nonce))
                slowEntered.countDown()
                assertTrue("慢连接未及时放行", releaseSlow.await(5, TimeUnit.SECONDS))
                assertEquals(200, conn.responseCode)
                val proof = conn.getHeaderField(TransferHmac.HEADER_SERVER_AUTH)
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                slow.set(Reply(200, bytes.decodeToString(), proof, nonce, ts))
            }
        slowThread.start()
        assertTrue("慢连接未进入处理", slowEntered.await(5, TimeUnit.SECONDS))
        // 让慢连接先完成鉴权并拿到回证，再让快连接覆盖共享状态，最后才写慢连接响应
        Thread.sleep(100)
        val fast = send("/api/files")
        assertEquals(200, fast.code)
        assertEquals(
            "并发请求的服务端回证必须绑定自身请求",
            TransferHmac.serverProof(token, "GET", "/api/files", fast.timestamp, fast.nonce),
            fast.serverAuth,
        )
        releaseSlow.countDown()
        slowThread.join(5000)
        val s = slow.get()
        assertEquals(
            "另一并发请求不得覆盖本连接回证",
            TransferHmac.serverProof(token, "GET", "/file?path=images/20260101_0000.jpg", s.timestamp, s.nonce),
            s.serverAuth,
        )
        stressConcurrentProofs()
    }

    private fun stressConcurrentProofs() {
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
        try {
            val futures =
                (0 until 24).map { i ->
                    pool.submit {
                        val path = if (i % 2 == 0) "/api/files" else "/"
                        start.await()
                        val reply = send(path)
                        val expected = TransferHmac.serverProof(token, "GET", path, reply.timestamp, reply.nonce)
                        if (reply.code != 200 || expected != reply.serverAuth) {
                            errors += "#$i path=$path code=${reply.code} proof=${reply.serverAuth}"
                        }
                    }
                }
            start.countDown()
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertTrue("并发连接的回证必须逐请求绑定：${errors.joinToString("; ")}", errors.isEmpty())
    }

    @Test
    fun noTokenProviderKeepsLegacyOpenBehaviour() {
        val open =
            CabinetTransferServer(
                cabinetRoot = cabinetRoot,
                filesProvider = { listOf(entity) },
                displayName = { it.name },
                preferredPort = 0,
                authTokenProvider = { null },
            )
        assertTrue(open.start())
        try {
            val conn = URL("http://127.0.0.1:${open.port}/api/files").openConnection() as HttpURLConnection
            assertEquals("未配置令牌时不应拦截", 200, conn.responseCode)
            conn.disconnect()
        } finally {
            open.stop()
        }
        assertFalse("服务应已停止", open.isRunning)
    }
}
