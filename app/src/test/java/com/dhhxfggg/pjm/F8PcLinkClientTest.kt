package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.FastChannelReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * 电脑端通道的字节级读取（#260）。
 *
 * `PcLinkClient` 原先 467 行零测试：字节读取、body 读满、失败重连这些最容易出错的逻辑
 * 全部埋在私有内部类里。抽成 [FastChannelReader] 后可以直接断言。
 *
 * 这两条是协议正确性的根基：
 *  - 响应头必须按**字节**读（中文文件名的 UTF-8 字节数大于字符数）；
 *  - body 必须**读满** Content-Length（少读一个字节，下个请求就错位）。
 */
class F8PcLinkClientTest {
    /** 一次只给 N 个字节的流：模拟真实 socket 的分段到达 */
    private class DripStream(
        private val bytes: ByteArray,
        private val chunk: Int,
    ) : InputStream() {
        private var pos = 0

        override fun read(): Int {
            if (pos >= bytes.size) return -1
            val b = bytes[pos].toInt() and 0xFF
            pos++
            return b
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (pos >= bytes.size) return -1
            val n = minOf(len, chunk, bytes.size - pos)
            System.arraycopy(bytes, pos, b, off, n)
            pos += n
            return n
        }
    }

    // ---------------- 读一行响应头 ----------------

    @Test
    fun readsAsciiLineUpToCrLf() {
        val reader = FastChannelReader(ByteArrayInputStream("HTTP/1.1 200 OK\r\nrest".toByteArray()))
        assertEquals("HTTP/1.1 200 OK", reader.readAsciiLine())
    }

    @Test
    fun readsAsciiLineAcrossChunkBoundaries() {
        // 一次只给 1 字节：真实 socket 就是这样分段的
        val reader = FastChannelReader(DripStream("Content-Length: 12\r\n".toByteArray(), 1))
        assertEquals("Content-Length: 12", reader.readAsciiLine())
    }

    @Test
    fun readsMultipleConsecutiveLines() {
        val reader = FastChannelReader(ByteArrayInputStream("a\r\nb\r\nc\r\n".toByteArray()))
        assertEquals("a", reader.readAsciiLine())
        assertEquals("b", reader.readAsciiLine())
        assertEquals("c", reader.readAsciiLine())
    }

    @Test
    fun emptyLineIsReturnedAsEmptyString() {
        // 头部结束的空行：必须是空串，不能是 null（null 会被当成「连接已断」）
        val reader = FastChannelReader(ByteArrayInputStream("\r\n".toByteArray()))
        assertEquals("", reader.readAsciiLine())
    }

    @Test
    fun nullWhenStreamEndsBeforeAnyByte() {
        val reader = FastChannelReader(ByteArrayInputStream(ByteArray(0)))
        assertNull("流已结束且没读到内容时必须返回 null", reader.readAsciiLine())
    }

    @Test
    fun partialLineIsReturnedWhenStreamEnds() {
        // 流断在行中间：已读到的内容不能丢（否则那一行的信息全没了）
        val reader = FastChannelReader(ByteArrayInputStream("partial".toByteArray()))
        assertEquals("partial", reader.readAsciiLine())
    }

    @Test
    fun utf8BodyIsNotMangledByByteWiseReading() {
        // 中文文件名的响应体：按字节读、按 UTF-8 解码，结果必须与原文一致。
        // 若按字符读（readLine），字节数与字符数不等 → 一直等不够 → 卡到超时。
        val body = "{\"skipped\":true,\"name\":\"夜空中最亮的星.mp3\"}"
        val header = "Content-Length: " + body.toByteArray(Charsets.UTF_8).size + "\r\n\r\n"
        val all = (header + body).toByteArray(Charsets.UTF_8)
        val reader = FastChannelReader(ByteArrayInputStream(all))
        var contentLength = 0
        while (true) {
            val line = reader.readAsciiLine()!!
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toInt()
            }
        }
        val buffer = ByteArray(contentLength)
        val read = reader.readFully(buffer, contentLength)
        assertEquals("必须读满 Content-Length", contentLength, read)
        val decoded = String(buffer, 0, read, Charsets.UTF_8)
        assertTrue("中文不得被截断或乱码", decoded.contains("夜空中最亮的星.mp3"))
    }

    // ---------------- 读满 body ----------------

    @Test
    fun readFullyReadsExactlyRequestedBytes() {
        val reader = FastChannelReader(ByteArrayInputStream(ByteArray(10) { it.toByte() }))
        val buffer = ByteArray(4)
        assertEquals(4, reader.readFully(buffer, 4))
        assertEquals(0, buffer[0].toInt())
        assertEquals(3, buffer[3].toInt())
    }

    @Test
    fun readFullyHandlesChunkedDelivery() {
        // 分段到达时必须继续读，直到读满
        val reader = FastChannelReader(DripStream(ByteArray(64) { it.toByte() }, 7))
        val buffer = ByteArray(64)
        assertEquals(64, reader.readFully(buffer, 64))
    }

    @Test
    fun readFullyReturnsShortCountWhenPeerDisconnects() {
        // 对端只发了 5 字节就断了：必须如实返回 5，而不是挂死或抛异常
        val reader = FastChannelReader(ByteArrayInputStream(ByteArray(5)))
        val buffer = ByteArray(10)
        assertEquals(5, reader.readFully(buffer, 10))
    }

    @Test
    fun readFullyReturnsZeroOnEmptyStream() {
        val reader = FastChannelReader(ByteArrayInputStream(ByteArray(0)))
        assertEquals(0, reader.readFully(ByteArray(4), 4))
    }

    @Test
    fun readFullyWithZeroLengthReadsNothing() {
        val reader = FastChannelReader(ByteArrayInputStream("abc".toByteArray()))
        assertEquals(0, reader.readFully(ByteArray(0), 0))
    }

    @Test
    fun twoBodiesInSequenceStayAligned() {
        // 连续两个请求的 body 必须各自读满 —— 少读一个字节，第二个请求就整体错位。
        val first = "{\"skipped\":false}"
        val second = "{\"skipped\":true}"
        val raw =
            (first + second).toByteArray(Charsets.UTF_8)
        val reader = FastChannelReader(ByteArrayInputStream(raw))
        val b1 = ByteArray(first.length)
        assertEquals(first.length, reader.readFully(b1, first.length))
        val b2 = ByteArray(second.length)
        assertEquals(second.length, reader.readFully(b2, second.length))
        assertEquals(first, String(b1, Charsets.UTF_8))
        assertEquals(second, String(b2, Charsets.UTF_8))
    }
}
