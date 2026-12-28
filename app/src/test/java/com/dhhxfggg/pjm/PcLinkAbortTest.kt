package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.PcLinkClient
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * S20b：传输「停止即断」回归测试。
 *
 * 旧实现点停止只置布尔标志；当前线程若阻塞在 socket 读/写（对端不读导致上传写阻塞、
 * 对端卡住不回数据导致取回读阻塞），标志要等当前缓冲写完或 30s 读超时后才被看到。
 * 要求 close()/abortActive() 立即关闭正在传输的连接，阻塞中的线程马上退出。
 */
class PcLinkAbortTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")

    /** 读到请求头的空行为止（模拟服务端已收到请求、但之后故意不读也不回） */
    private fun readRequestHead(input: InputStream) {
        var state = 0
        while (true) {
            val b = input.read()
            if (b < 0) return
            state =
                when {
                    state == 3 && b == '\n'.code -> return
                    (state == 0 || state == 2) && b == '\r'.code -> state + 1
                    state == 1 && b == '\n'.code -> 2
                    else -> 0
                }
        }
    }

    @Test
    fun abortDisconnectsBlockedDownloadImmediately() {
        val server = ServerSocket(0, 5, loopback)
        val accepted = AtomicReference<Socket?>()
        val ready = CountDownLatch(1)
        val acceptor =
            thread(isDaemon = true, name = "pjm-test-stall-download") {
                runCatching {
                    val s = server.accept()
                    accepted.set(s)
                    readRequestHead(s.getInputStream())
                    val out = s.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 1000000\r\n\r\n")
                            .toByteArray(Charsets.US_ASCII),
                    )
                    out.write(ByteArray(1024) { 7 })
                    out.flush()
                    ready.countDown()
                    // 故意不再发送也不关闭：模拟对端卡住
                    Thread.sleep(60_000)
                }
            }
        val client = PcLinkClient(base = "http://127.0.0.1:${server.localPort}")
        val target = File(tmp.root, "download.bin")
        val firstBytes = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        val worker =
            thread(isDaemon = true, name = "pjm-test-download-worker") {
                try {
                    client.download(
                        category = "images",
                        date = "2026-01-01",
                        name = "a.jpg",
                        target = target,
                        onBytes = { if (it >= 1024L) firstBytes.countDown() },
                        isCancelled = { false },
                        expectedSize = 1_000_000L,
                    )
                } catch (t: Throwable) {
                    failure.set(t)
                } finally {
                    done.countDown()
                }
            }
        try {
            assertTrue("测试服务端应已收到取回请求并发出首块数据", ready.await(5, TimeUnit.SECONDS))
            assertTrue("取回应先收到第一块数据", firstBytes.await(5, TimeUnit.SECONDS))
            val started = System.nanoTime()
            client.close()
            val finished = done.await(2, TimeUnit.SECONDS)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("点停止后必须立即断开阻塞在读取上的取回连接（2 秒内退出），实际 ${elapsedMs}ms 后仍在阻塞", finished)
            assertNotNull("断开后取回应以异常退出，不能把半截文件当成功", failure.get())
        } finally {
            server.close()
            runCatching { accepted.get()?.close() }
            worker.join(5000)
            acceptor.interrupt()
        }
    }

    @Test
    fun closeAbortsBlockedHttpUploadAfterFastChannelFallsBack() {
        // 生产默认 base 为 http://127.0.0.1:8788，快速通道由 base.replace(":8788", ":8789") 得到；
        // 用真实默认端口模拟「8789 首连失败后回退 8788 HTTP」路径（端口冲突时失败会直接暴露）。
        val httpServer = ServerSocket()
        val fastServer = ServerSocket()
        try {
            httpServer.bind(java.net.InetSocketAddress(loopback, 8788))
            fastServer.bind(java.net.InetSocketAddress(loopback, 8789))
        } catch (e: Exception) {
            runCatching { httpServer.close() }
            runCatching { fastServer.close() }
            throw AssertionError("测试需要本机 8788/8789 回环端口空闲", e)
        }
        val fastAccepted = CountDownLatch(1)
        val httpAccepted = CountDownLatch(1)
        val httpSocket = AtomicReference<Socket?>()
        val fastThread =
            thread(isDaemon = true, name = "pjm-test-fast-closes") {
                runCatching {
                    val s = fastServer.accept()
                    // 模拟旧连接被电脑端工具重启关闭：首连失败、重连被拒，于是回退到 HTTP
                    s.close()
                    fastServer.close()
                    fastAccepted.countDown()
                }
            }
        val httpThread =
            thread(isDaemon = true, name = "pjm-test-stall-upload") {
                runCatching {
                    val s = httpServer.accept()
                    httpSocket.set(s)
                    readRequestHead(s.getInputStream())
                    httpAccepted.countDown()
                    // 故意不再读 body：客户端写满内核缓冲后阻塞在 write
                    Thread.sleep(60_000)
                }
            }
        val payload = File(tmp.root, "upload.bin").apply { writeBytes(ByteArray(32 * 1024 * 1024) { 1 }) }
        val client = PcLinkClient(base = "http://127.0.0.1:${httpServer.localPort}")
        val failure = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        val worker =
            thread(isDaemon = true, name = "pjm-test-upload-worker") {
                try {
                    client.upload(
                        category = "images",
                        date = "2026-01-01",
                        name = "upload.bin",
                        uuid = "uuid-1",
                        file = payload,
                        index = 1,
                        total = 1,
                        isCancelled = { false },
                        onBytes = {},
                    )
                } catch (t: Throwable) {
                    failure.set(t)
                } finally {
                    done.countDown()
                }
            }
        try {
            assertTrue("快速通道应连接 HTTP 端口相邻的端口 P+1（8788→8789）", fastAccepted.await(5, TimeUnit.SECONDS))
            assertTrue("快速通道不可用后应回退到 HTTP 上传", httpAccepted.await(5, TimeUnit.SECONDS))
            // 给客户端一点时间把内核缓冲写满、真正阻塞在 write 上
            Thread.sleep(800)
            assertTrue("32MB 上传在服务端不读时不应提前完成", !done.await(200, TimeUnit.MILLISECONDS))
            val started = System.nanoTime()
            client.close()
            val finished = done.await(2, TimeUnit.SECONDS)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("点停止后必须立即断开阻塞在写入上的 HTTP 上传连接（2 秒内退出），实际 ${elapsedMs}ms 后仍在阻塞", finished)
            assertNotNull("断开后上传应以异常退出", failure.get())
        } finally {
            httpServer.close()
            runCatching { fastServer.close() }
            runCatching { httpSocket.get()?.close() }
            worker.join(5000)
            fastThread.interrupt()
            httpThread.interrupt()
        }
    }
}
