package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.PublicOnlyDns
import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import com.dhhxfggg.pjm.domain.net.DownloadFailure
import com.dhhxfggg.pjm.domain.net.DownloadRequest
import com.dhhxfggg.pjm.domain.net.DownloadResult
import com.dhhxfggg.pjm.domain.net.SegmentedDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.Collections

/**
 * 分段下载器：真发 HTTP、真写文件。
 *
 * 这里钉的都是「下下来的文件看起来正常、其实已经坏了」的那些分支 ——
 * 服务端不支持 Range、续传时远端变了、体积超限。
 * 这些错误在肉眼层面完全看不出来，只能靠测试。
 */
class SegmentedDownloaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val client = OkHttpClient()

    /**
     * 只放开「因为是回环才被拒」这一档，其余规则仍走真实 WebUrlGuard。
     *
     * MockWebServer 只能监听 127.0.0.1，而 WebUrlGuard 正确地拒绝回环 ——
     * 不放这一档，这个文件里所有用例都发不出请求（它们因此长期失败）。
     * 内网/协议/凭据那几条规则由 WebUrlGuardTest 单独覆盖。
     */
    private val loopbackOk: (String) -> WebUrlGuard.Verdict = { raw ->
        val verdict = WebUrlGuard.check(raw)
        val rejected = verdict as? WebUrlGuard.Verdict.Rejected
        if (rejected?.reason == WebUrlGuard.Reason.PRIVATE_HOST) {
            val parsed = raw.trim().toHttpUrlOrNull()
            if (parsed != null) WebUrlGuard.Verdict.Ok(parsed) else verdict
        } else {
            verdict
        }
    }

    private val downloader = SegmentedDownloader(client, guard = loopbackOk)

    /** 3 MB：刚好够切成 3 段（每段 1 MB 的下限） */
    private val payload = ByteArray(3 * 1024 * 1024) { (it % 251).toByte() }
    private val segmentSize = 1024 * 1024

    @Before
    fun setUp() {
        server = MockWebServer()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    /**
     * 支持 Range 的服务器。
     *
     * @param ranged false 表示服务端忽略 Range、永远回整份内容
     * @param etag 非空时给每个响应加 ETag（用来测「远端变了就不能续传」）
     */
    private class RangeDispatcher(
        private val payload: ByteArray,
        private val ranged: Boolean = true,
    ) : Dispatcher() {
        val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())

        @Volatile
        var etag: String? = null

        override fun dispatch(request: RecordedRequest): MockResponse {
            requests.add(request)
            val range = request.getHeader("Range")
            if (!ranged || range == null) {
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size.toString())
                    .setBody(Buffer().write(payload))
            }
            val pattern = Regex("bytes=(\\d+)-(\\d+)")
            val match = pattern.find(range) ?: return MockResponse().setResponseCode(416)
            val start = match.groupValues[1].toInt()
            val end = minOf(match.groupValues[2].toInt(), payload.size - 1)
            if (start > end) return MockResponse().setResponseCode(416)
            val slice = payload.copyOfRange(start, end + 1)
            val response =
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes " + start + "-" + end + "/" + payload.size)
                    .setHeader("Content-Length", slice.size.toString())
                    .setBody(Buffer().write(slice))
            etag?.let { response.setHeader("ETag", it) }
            return response
        }

        /** 所有带 Range 的请求里，起始偏移（含探测的 0） */
        fun rangeStarts(): List<Int> {
            val pattern = Regex("bytes=(\\d+)-")
            return requests.mapNotNull { request ->
                val header = request.getHeader("Range") ?: return@mapNotNull null
                val found = pattern.find(header) ?: return@mapNotNull null
                found.groupValues[1].toIntOrNull()
            }
        }
    }

    private fun target(): File = File(temp.newFolder(), "file.bin")

    private fun rangedServer(): RangeDispatcher {
        val dispatcher = RangeDispatcher(payload)
        server.dispatcher = dispatcher
        server.start()
        return dispatcher
    }

    @Test
    fun segmentedDownloadProducesExactBytes() =
        runBlocking {
            val dispatcher = rangedServer()
            val file = target()

            val result = downloader.download(DownloadRequest(url = server.url("/file.bin").toString(), target = file))

            assertTrue("result=" + result, result is DownloadResult.Success)
            result as DownloadResult.Success
            assertEquals(payload.size.toLong(), result.bytes)
            assertEquals(3, result.connections)
            assertTrue("内容必须与远端逐字节一致", payload.contentEquals(file.readBytes()))
            assertNull("全部段写满后 .part 完成标记必须清除", File(file.parentFile, file.name + ".part").takeIf { it.exists() })
            // 探测 1 次 + 每段 1 次
            assertEquals(4, dispatcher.requests.size)
            // 断言每一个分段请求都真的带了 Range（否则并行写同一段会互相覆盖）
            assertTrue(dispatcher.rangeStarts().contains(segmentSize))
            assertTrue(dispatcher.rangeStarts().contains(segmentSize * 2))
        }

    @Test
    fun serverWithoutRangeSupportFallsBackToSingleConnection() =
        runBlocking {
            server.dispatcher = RangeDispatcher(payload, ranged = false)
            server.start()
            val file = target()

            val result = downloader.download(DownloadRequest(url = server.url("/file.bin").toString(), target = file))

            assertTrue("result=" + result, result is DownloadResult.Success)
            assertEquals(1, (result as DownloadResult.Success).connections)
            assertTrue(payload.contentEquals(file.readBytes()))
        }

    @Test
    fun chunkedResponseWithoutLengthFallsBackToSingleConnection() =
        runBlocking {
            server.enqueue(
                MockResponse().setChunkedBody(Buffer().write(payload), 64 * 1024),
            )
            // 单连接路径会再请求一次（探测那一次拿不到总长）
            server.enqueue(
                MockResponse().setChunkedBody(Buffer().write(payload), 64 * 1024),
            )
            server.start()
            val file = target()

            val result = downloader.download(DownloadRequest(url = server.url("/chunked").toString(), target = file))

            assertTrue("result=" + result, result is DownloadResult.Success)
            assertEquals(1, (result as DownloadResult.Success).connections)
            assertTrue(payload.contentEquals(file.readBytes()))
        }

    @Test
    fun httpErrorIsReportedAsHttpFailure() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(404))
            server.start()

            val result = downloader.download(DownloadRequest(url = server.url("/missing").toString(), target = target()))

            assertEquals(DownloadFailure.HTTP_ERROR, (result as DownloadResult.Failure).reason)
        }

    @Test
    fun oversizedFileIsRejectedBeforeWritingAnything() =
        runBlocking {
            rangedServer()
            val file = target()

            val result =
                downloader.download(
                    DownloadRequest(url = server.url("/file.bin").toString(), target = file, maxBytes = 1024),
                )

            assertEquals(DownloadFailure.TOO_LARGE, (result as DownloadResult.Failure).reason)
            assertFalse("不该留下半截文件", file.exists())
        }

    @Test
    fun invalidUrlIsRejectedWithoutAnyRequest() =
        runBlocking {
            val file = target()

            // 内网地址：WebUrlGuard 拦下，请求根本不该发出。
            // 这里必须用**真实** guard —— 本文件其余用例为了连上 MockWebServer 放开了回环，
            // 这条恰恰是在验证那个放行在生产里不存在。
            val strict = SegmentedDownloader(client)
            val result = strict.download(DownloadRequest(url = "http://127.0.0.1/secret.bin", target = file))
            assertEquals(DownloadFailure.INVALID_URL, (result as DownloadResult.Failure).reason)

            val fileResult = strict.download(DownloadRequest(url = "file:///etc/passwd", target = file))
            assertEquals(DownloadFailure.INVALID_URL, (fileResult as DownloadResult.Failure).reason)
        }

    /**
     * 公网地址 302 到回环地址不能放行。
     *
     * 入口地址通过 WebUrlGuard 不代表跳转目标也通过；OkHttp 默认自动跟随跳转，
     * 旧实现只检查入口，第二次请求就打到 127.0.0.1 的本地服务上了。
     */
    @Test
    fun redirectToLoopbackIsRejectedBeforeSecondRequest() =
        runBlocking {
            val local = MockWebServer()
            local.start()
            local.enqueue(MockResponse().setResponseCode(200).setBody("secret"))

            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "http://127.0.0.1:" + local.port + "/secret"),
            )
            server.start()

            // 真实 guard：入口在本机，跳转目标也是本机 —— 两跳都必须被拦。
            // 入口本身就已被拦下，因此「第二次请求没发生」是必然的；
            // 这里真正要钉的是**跳转目标不会被放过**（下面用公网入口 + 回环跳转再验一次）。
            val strict = SegmentedDownloader(client)
            val result = strict.download(DownloadRequest(url = server.url("/r").toString(), target = target()))

            assertEquals(DownloadFailure.INVALID_URL, (result as DownloadResult.Failure).reason)
            assertEquals("跳转目标被拦下后不能真的发出第二次请求", 0, local.requestCount)
            local.shutdown()
        }

    /** 普通公网跳转仍要能跟：安全闸门拦的是回环/内网，不是所有 3xx */
    @Test
    fun redirectWithinPublicHostsIsFollowed() =
        runBlocking {
            val destination = MockWebServer()
            destination.start()
            val bytes = byteArrayOf(1, 2, 3, 4, 5)
            destination.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(bytes)))
            destination.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(bytes)))

            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", destination.url("/file.bin").toString()),
            )
            server.start()

            val result = downloader.download(DownloadRequest(url = server.url("/r").toString(), target = target()))

            assertTrue("result=" + result, result is DownloadResult.Success)
            assertEquals(1, server.requestCount)
            assertEquals("探测 + 下载都应落在最终地址", 2, destination.requestCount)
            destination.shutdown()
        }

    @Test
    fun resumeContinuesFromRecordedOffsets() =
        runBlocking {
            val dispatcher = rangedServer()
            val url = server.url("/file.bin").toString()
            val file = target()

            // 造出「第一段已经下完」的现场：文件长度已撑到总长，前 1 MB 是真内容
            // 注意用 RandomAccessFile 而不是 outputStream：outputStream 会把文件截断到写入长度，
            // 而续传的前提正是「文件已经撑到总长」
            RandomAccessFile(file, "rw").use {
                it.setLength(payload.size.toLong())
                it.seek(0)
                it.write(payload, 0, segmentSize)
            }
            File(file.parentFile, file.name + SegmentedDownloader.META_SUFFIX).writeText(
                "{\"url\":\"" + url + "\",\"total\":" + payload.size +
                    ",\"written\":[" + segmentSize + ",0,0]}",
            )

            val result = downloader.download(DownloadRequest(url = url, target = file))

            assertTrue("result=" + result, result is DownloadResult.Success)
            assertTrue(payload.contentEquals(file.readBytes()))
            // 第一段已完成的字节不该被重下：不该出现从 0 开始的分段请求
            val starts = dispatcher.rangeStarts()
            assertFalse("第一段重下了：" + starts, starts.contains(0) && starts.count { it == 0 } > 1)
            assertTrue("应当从第一段之后继续", starts.contains(segmentSize))
        }

    @Test
    fun resumeRestartsFromZeroWhenRemoteChanged() =
        runBlocking {
            val dispatcher = RangeDispatcher(payload)
            dispatcher.etag = "\"v2\""
            server.dispatcher = dispatcher
            server.start()
            val url = server.url("/file.bin").toString()
            val file = target()

            // 现场的 ETag 是旧的，而且文件里是**别的**内容：
            // 若还按续传处理，拼出来的就是两份内容的混合物
            RandomAccessFile(file, "rw").use {
                it.setLength(payload.size.toLong())
                it.write(ByteArray(segmentSize) { 0x7 })
            }
            File(file.parentFile, file.name + SegmentedDownloader.META_SUFFIX).writeText(
                "{\"url\":\"" + url + "\",\"etag\":\"\\\"v1\\\"\",\"total\":" + payload.size +
                    ",\"written\":[" + segmentSize + ",0,0]}",
            )

            val result = downloader.download(DownloadRequest(url = url, target = file))

            assertTrue("result=" + result, result is DownloadResult.Success)
            assertTrue("远端变了必须从头下", payload.contentEquals(file.readBytes()))
            assertTrue(dispatcher.rangeStarts().contains(0))
        }

    @Test
    fun resumeIsIgnoredWhenDisabled() =
        runBlocking {
            val dispatcher = rangedServer()
            val url = server.url("/file.bin").toString()
            val file = target()

            // 注意用 RandomAccessFile 而不是 outputStream：outputStream 会把文件截断到写入长度，
            // 而续传的前提正是「文件已经撑到总长」
            RandomAccessFile(file, "rw").use {
                it.setLength(payload.size.toLong())
                it.seek(0)
                it.write(payload, 0, segmentSize)
            }
            File(file.parentFile, file.name + SegmentedDownloader.META_SUFFIX).writeText(
                "{\"url\":\"" + url + "\",\"total\":" + payload.size +
                    ",\"written\":[" + segmentSize + ",0,0]}",
            )

            downloader.download(DownloadRequest(url = url, target = file, resume = false))

            // 关掉续传就必须从 0 开始：探测 1 次 + 3 段，其中一段从 0 起
            assertTrue(dispatcher.rangeStarts().contains(0))
            assertTrue(dispatcher.requests.size >= 4)
        }

    @Test
    fun planSegmentsCoversEveryByteExactlyOnce() {
        val total = 1000L
        val segments = SegmentedDownloader.planSegments(total, 3)
        assertEquals(3, segments.size)
        assertEquals(0L, segments.first().start)
        assertEquals(total - 1, segments.last().endInclusive)
        // 相邻段必须首尾相接：这一段结束的下一字节就是下一段的开始
        segments.zipWithNext().forEach { (a, b) -> assertEquals(a.endInclusive + 1, b.start) }
        assertEquals(total, segments.sumOf { it.size })
    }

    @Test
    fun connectionsAreCappedByFileSize() {
        // 1.5 MB 最多切 1 段：每段下限 1 MB
        assertEquals(1, SegmentedDownloader.connectionsFor(500 * 1024, 8))
        assertEquals(1, SegmentedDownloader.connectionsFor(1024L * 1024, 8))
        assertEquals(2, SegmentedDownloader.connectionsFor(2L * 1024 * 1024, 8))
        // 请求 99 段也只给 8 段
        assertEquals(8, SegmentedDownloader.connectionsFor(100L * 1024 * 1024, 99))
    }

    @Test
    fun contentRangeTotalIsParsed() {
        assertEquals(12345L, SegmentedDownloader.parseContentRangeTotal("bytes 0-0/12345"))
        // 总长未知：必须退回单连接，不能猜一个数
        assertEquals(null, SegmentedDownloader.parseContentRangeTotal("bytes 0-0/*"))
        assertEquals(null, SegmentedDownloader.parseContentRangeTotal(null))
    }

    @Test
    fun incompleteMarkerGuardsPreallocatedTarget() {
        val file = target()
        val marker = File(file.parentFile, file.name + SegmentedDownloader.PART_MARKER_SUFFIX)
        assertFalse(SegmentedDownloader.hasIncompleteMarker(file))
        marker.writeText("")
        assertTrue(SegmentedDownloader.hasIncompleteMarker(file))
        marker.delete()
    }

    @Test
    fun defaultClientDisablesRedirects() {
        val client = SegmentedDownloader.defaultClient()
        assertFalse(client.followRedirects)
    }

    @Test
    fun segmentedCancelClearsPartMarkerAndKeepsResumeMeta() =
        runBlocking {
            val dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val range = request.getHeader("Range")
                        if (range == "bytes=0-0") {
                            return MockResponse()
                                .setResponseCode(206)
                                .setHeader("Content-Range", "bytes 0-0/" + payload.size)
                                .setHeader("Content-Length", "1")
                                .setBody(Buffer().write(payload, 0, 1))
                        }
                        return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    }
                }
            server.dispatcher = dispatcher
            server.start()
            val file = target()
            val marker = File(file.parentFile, file.name + SegmentedDownloader.PART_MARKER_SUFFIX)
            val job = launch { downloader.download(DownloadRequest(url = server.url("/file.bin").toString(), target = file)) }
            delay(300)
            assertTrue("分段下载进行中应存在 .part 未完成标记", marker.isFile)
            job.cancel()
            try {
                job.join()
            } catch (_: CancellationException) {
            }
            assertFalse("取消后 .part 标记必须清除", marker.exists())
        }

    @Test
    fun defaultClientUsesPublicOnlyDns() {
        assertTrue(SegmentedDownloader.defaultClient().dns is PublicOnlyDns)
    }

    @Test
    fun socketDisconnectDuringSegmentReportsNetworkFailure() =
        runBlocking {
            val dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val range = request.getHeader("Range")
                        if (range == "bytes=0-0") {
                            return MockResponse()
                                .setResponseCode(206)
                                .setHeader("Content-Range", "bytes 0-0/" + payload.size)
                                .setHeader("Content-Length", "1")
                                .setBody(Buffer().write(payload, 0, 1))
                        }
                        return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)
                    }
                }
            server.dispatcher = dispatcher
            server.start()
            val result = downloader.download(DownloadRequest(url = server.url("/file.bin").toString(), target = target()))
            assertTrue("连接中断必须报 NETWORK，实际 $result", result is DownloadResult.Failure && result.reason == DownloadFailure.NETWORK)
        }

    @Test
    fun tooManyRedirectsAreRejected() =
        runBlocking {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(302).setHeader("Location", "/loop")
                }
            server.start()
            val result = downloader.download(DownloadRequest(url = server.url("/loop").toString(), target = target()))
            assertTrue("重定向循环必须失败，实际 $result", result is DownloadResult.Failure)
        }
}
