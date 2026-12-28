package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.CabinetTransferServer
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException

/**
 * S20a：传输服务停服必须关闭**所有**已接受的连接，包括还在线程池队列里等待的连接。
 *
 * 旧实现只在进入 handle() 后才把 socket 放进 activeSockets：
 *  - 8 个 worker 被慢连接占满时，队列里排队的已接受连接不在登记表里；
 *  - stop() 只关 activeSockets、关 serverSocket、shutdownNow，排队 socket 仍保持打开；
 *  - 且 stop() 直接遍历未加锁的 synchronizedSet，worker 同时增删会抛 ConcurrentModificationException。
 */
class TransferServerStopQueuedSocketsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun openClient(port: Int): Socket =
        Socket().apply {
            connect(InetSocketAddress("127.0.0.1", port), 3000)
            soTimeout = 1500
        }

    private fun assertClosedSoon(
        label: String,
        socket: Socket,
    ) {
        try {
            val b = socket.getInputStream().read()
            assertTrue("$label: 服务已停，连接必须已关闭（EOF），实际读到 $b", b == -1)
        } catch (expected: SocketException) {
            // connection reset / socket closed 同样说明连接已被服务端关掉
        } catch (timeout: SocketTimeoutException) {
            throw AssertionError("$label: 停服后连接仍挂着不关（读超时）", timeout)
        }
    }

    @Test
    fun stopClosesConnectionsStillQueuedInPool() {
        val root = tmp.newFolder("cabinet")
        val server = CabinetTransferServer(root, { emptyList() }, { it.name }, preferredPort = 0)
        assertTrue("服务应在临时端口启动", server.start())
        val port = server.port
        val clients = ArrayList<Socket>()
        try {
            // 8 个 worker 全被只发了半行请求的连接占住（readLineLimited 阻塞读）
            repeat(8) { i ->
                openClient(port).also {
                    clients.add(it)
                    it.getOutputStream().write("GET /api/hello HTTP/1.1\r\n".toByteArray())
                    it.getOutputStream().flush()
                }
                Thread.sleep(30)
            }
            // 再来的连接会被 accept 但进队列等 worker，旧实现不登记它们
            repeat(3) { i ->
                val queued = openClient(port)
                clients.add(queued)
                Thread.sleep(80)
            }
            server.stop()
            assertTrue("停服后 isRunning 必须为 false", !server.isRunning)
            clients.forEachIndexed { idx, socket -> assertClosedSoon("client#$idx", socket) }
        } finally {
            clients.forEach { runCatching { it.close() } }
            runCatching { server.stop() }
        }
    }
}
