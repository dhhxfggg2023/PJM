package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.PcLinkClient
import com.dhhxfggg.pjm.domain.transfer.TransferErrorKind
import com.dhhxfggg.pjm.domain.transfer.TransferUploadException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** PcLinkClient 对快速通道假成功/丢原因、Range 断点下载、兼容令牌的协议回归。 */
class PcLinkRecoveryClientTest {
    private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")

    private fun readHeadBytes(input: java.io.InputStream): Map<String, String> {
        val head = java.io.ByteArrayOutputStream()
        val tail = IntArray(4)
        var idx = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            head.write(b)
            tail[idx % 4] = b
            idx++
            if (idx >= 4) {
                val n = idx - 4
                if (tail[n % 4] == 13 && tail[(n + 1) % 4] == 10 && tail[(n + 2) % 4] == 13 && tail[(n + 3) % 4] == 10) break
            }
        }
        val map = linkedMapOf<String, String>()
        for (line in String(head.toByteArray(), StandardCharsets.UTF_8).split("\r\n").drop(1)) {
            val i = line.indexOf(':')
            if (i > 0) map[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        return map
    }

    private fun drainBody(
        sock: Socket,
        len: Int,
    ) {
        if (len <= 0) return
        val buf = ByteArray(8192)
        var remain = len
        while (remain > 0) {
            val n = sock.getInputStream().read(buf, 0, minOf(buf.size, remain))
            if (n < 0) break
            remain -= n
        }
    }

    private fun fastReply(
        code: String,
        json: String,
    ): ByteArray {
        val b = json.toByteArray(StandardCharsets.UTF_8)
        val head = "HTTP/1.1 $code\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: keep-alive\r\n\r\n"
        return head.toByteArray(StandardCharsets.UTF_8) + b
    }

    private fun runFastServer(
        port: Int,
        observeMs: Long,
        respond: (Int) -> ByteArray,
    ): Triple<PcLinkClient, () -> Int, () -> Unit> {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(loopback, port))
        val count = AtomicInteger(0)
        val worker =
            thread(isDaemon = true) {
                try {
                    var idx = 0
                    val deadline = System.currentTimeMillis() + observeMs
                    server.soTimeout = 200
                    while (System.currentTimeMillis() < deadline) {
                        val sock =
                            try {
                                server.accept()
                            } catch (_: SocketTimeoutException) {
                                continue
                            }
                        sock.use { s ->
                            s.soTimeout = 1500
                            val h = readHeadBytes(s.getInputStream())
                            idx++
                            count.incrementAndGet()
                            drainBody(s, h["content-length"]?.toIntOrNull() ?: 0)
                            runCatching {
                                s.getOutputStream().write(respond(idx))
                                s.getOutputStream().flush()
                            }
                        }
                    }
                } finally {
                    runCatching { server.close() }
                }
            }
        return Triple(
            PcLinkClient(base = "http://127.0.0.1:8788"),
            { count.get() },
            {
                runCatching { server.close() }
                worker.interrupt()
                worker.join(2000)
            },
        )
    }

    @Test
    fun fastFat32FailureThrowsFatalFormatWithReasonAndDoesNotReuploadWholeFile() {
        val (client, countRef, stop) =
            runFastServer(
                8789,
                700,
                respond = { fastReply("400 Bad Request", "{\"ok\":false,\"error\":\"目标磁盘是 FAT32，单文件不能超过 4GB\"}") },
            )
        val file =
            File.createTempFile("fat32", ".bin").apply {
                writeBytes(ByteArray(8192) { 1 })
                deleteOnExit()
            }
        try {
            client.upload("videos", "2026-01-01", "big.mp4", "u1", file, 1, 1, { false }, {})
            fail("电脑拒绝接收（ok:false）时必须抛异常，绝不能当成传完")
        } catch (e: TransferUploadException) {
            assertEquals(TransferErrorKind.FATAL_FORMAT, e.kind)
            assertTrue("错误原因不能被 HTTP 400 状态行吞掉: " + e.message, e.message.orEmpty().contains("FAT32"))
            Thread.sleep(500)
            assertEquals("FAT32 属于确定性失败，绝不能再把整个文件重传第二遍", 1, countRef())
        } finally {
            client.close()
            stop()
        }
    }

    @Test
    fun fastAuthFailureThrowsFatalAuthWithoutRetry() {
        val (client, countRef, stop) =
            runFastServer(
                8789,
                700,
                respond = { fastReply("400 Bad Request", "{\"ok\":false,\"error\":\"auth\",\"upgrade\":1}") },
            )
        val file =
            File.createTempFile("auth", ".bin").apply {
                writeBytes(ByteArray(1024))
                deleteOnExit()
            }
        try {
            client.upload("images", "2026-01-01", "a.jpg", "u1", file, 1, 1, { false }, {})
            fail("auth 失败必须抛异常")
        } catch (e: TransferUploadException) {
            assertEquals(TransferErrorKind.FATAL_AUTH, e.kind)
            Thread.sleep(500)
            assertEquals(1, countRef())
        } finally {
            client.close()
            stop()
        }
    }

    @Test
    fun legacyBearerHeaderIsSentAlongsideHmacForOldPcCompatibility() {
        val srv = ServerSocket(0, 50, loopback)
        var gotHeader: String? = null
        thread(isDaemon = true) {
            srv.accept().use { sock ->
                val h = readHeadBytes(sock.getInputStream())
                gotHeader = h["x-pjm-token"]
                sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 3\r\n\r\nabc".toByteArray(StandardCharsets.UTF_8))
                sock.getOutputStream().flush()
            }
            srv.close()
        }
        Thread.sleep(100)
        val authed = PcLinkClient(base = "http://127.0.0.1:" + srv.localPort, authTokenProvider = { "0123456789abcdef0123456789abcdef" })
        val target = File.createTempFile("tok", ".part").apply { deleteOnExit() }
        authed.download("images", "2026-01-01", "a.jpg", target, {}, { false }, 3L)
        assertEquals("手机端每次请求同时携带 X-PJM-Token 以兼容旧版电脑工具", "0123456789abcdef0123456789abcdef", gotHeader)
    }

    @Test
    fun downloadSendsRangeAndAppendsOn206ButOverwritesOn200() {
        val payload = ByteArray(1000) { (it % 251).toByte() }
        val server = ServerSocket(0, 50, loopback)
        val seenRanges = mutableListOf<String>()
        thread(isDaemon = true) {
            repeat(2) { idx ->
                server.accept().use { sock ->
                    val h = readHeadBytes(sock.getInputStream())
                    val range = h["range"] ?: ""
                    synchronized(seenRanges) { seenRanges.add(range) }
                    val part = if (idx == 0) payload.copyOfRange(400, payload.size) else payload
                    val code = if (idx == 0) "206 Partial Content" else "200 OK"
                    val extra = if (idx == 0) "Content-Range: bytes 400-999/1000\r\n" else ""
                    val headBytes = ("HTTP/1.1 " + code + "\r\nContent-Type: application/octet-stream\r\nContent-Length: " + part.size + "\r\n" + extra + "\r\n").toByteArray(StandardCharsets.UTF_8)
                    sock.getOutputStream().write(headBytes + part)
                    sock.getOutputStream().flush()
                }
            }
            server.close()
        }
        Thread.sleep(80)
        val client = PcLinkClient(base = "http://127.0.0.1:" + server.localPort)
        val target =
            File.createTempFile("dl-resume", ".part").apply {
                writeBytes(payload.copyOfRange(0, 400))
                deleteOnExit()
            }
        client.download("videos", "2026-01-01", "v.mp4", target, {}, { false }, 1000L)
        assertEquals(1000L, target.length())
        assertTrue(target.readBytes().contentEquals(payload))
        assertEquals("bytes=400-", seenRanges[0])

        target.writeBytes(payload.copyOfRange(0, 400))
        client.download("videos", "2026-01-01", "v.mp4", target, {}, { false }, 1000L)
        assertEquals("旧电脑不支持 Range 返回 200 时必须截断重写而非追加", 1000L, target.length())
        assertTrue(target.readBytes().contentEquals(payload))
        assertEquals("bytes=400-", seenRanges[1])
    }
}
