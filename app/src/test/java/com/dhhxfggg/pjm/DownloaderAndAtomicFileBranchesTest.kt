package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import com.dhhxfggg.pjm.domain.net.DownloadFailure
import com.dhhxfggg.pjm.domain.net.DownloadProgress
import com.dhhxfggg.pjm.domain.net.DownloadRequest
import com.dhhxfggg.pjm.domain.net.DownloadResult
import com.dhhxfggg.pjm.domain.net.SegmentedDownloader
import com.dhhxfggg.pjm.domain.net.describe
import com.dhhxfggg.pjm.domain.util.BackupCleanupDecision
import com.dhhxfggg.pjm.domain.util.DurableFiles
import com.dhhxfggg.pjm.domain.util.FileTypeSniffer
import com.dhhxfggg.pjm.domain.util.LrcParser
import com.dhhxfggg.pjm.domain.util.decideCancellationCleanup
import com.dhhxfggg.pjm.domain.util.decideFailureCleanup
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 纯 JVM（不挂 Robolectric）的分支测试。
 *
 * 为什么必须纯 JVM：AGP 的 JaCoCo agent 在 Robolectric 下因 SandboxClassLoader 改写类字节码
 * 导致 classId 对不上，Robolectric 测试不会计入行覆盖率。本类覆盖分段下载器的重定向/上限/单连接分支
 * 与纯 JVM 文件替换、魔数嗅探、LRC 解析，所有用例既验证真实行为也真实计入覆盖率。
 */
class DownloaderAndAtomicFileBranchesTest {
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
        runCatching { server.shutdown() }
    }

    private fun downloader(allow: (String) -> Boolean = { true }) =
        SegmentedDownloader(
            client =
                OkHttpClient
                    .Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build(),
            guard = { WebUrlGuard.Verdict.Ok(it.toHttpUrl()) },
            allowUrl = allow,
        )

    @Test
    fun progressFractionAndFailureDescriptionsAreStable() {
        assertEquals(0f, DownloadProgress(10, 0).fraction)
        assertEquals(0.5f, DownloadProgress(50, 100).fraction)
        assertEquals(1f, DownloadProgress(200, 100).fraction)
        assertEquals(0f, DownloadProgress(0, 100).fraction)
        for (f in DownloadFailure.entries) assertTrue(f.describe().isNotBlank())
        assertEquals("自定义详情", DownloadResult.Failure(DownloadFailure.NETWORK, "自定义详情").message())
        assertEquals(DownloadFailure.EMPTY.describe(), DownloadResult.Failure(DownloadFailure.EMPTY).message())
    }

    @Test
    fun rejectUrlsOutsideAllowListBeforeConnecting() =
        runBlocking {
            val target = File(temp.root, "a.bin")
            val r = downloader(allow = { false }).download(DownloadRequest(server.url("/a").toString(), target))
            assertTrue(r is DownloadResult.Failure && r.reason == DownloadFailure.INVALID_URL)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun rejectByGuardReturnsInvalidUrlWithGuardDescription() =
        runBlocking {
            val rejected = SegmentedDownloader(client = OkHttpClient(), guard = { WebUrlGuard.check("http://127.0.0.1/x") })
            val target = File(temp.root, "guard.bin")
            val r = rejected.download(DownloadRequest("http://127.0.0.1/x", target))
            assertTrue(r is DownloadResult.Failure && r.reason == DownloadFailure.INVALID_URL)
            assertFalse(target.exists())
        }

    @Test
    fun oversizedDeclaredLengthIsRejectedBeforeBodyDownload() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Length", "500000").setBody("x".repeat(1024)))
            val target = File(temp.root, "big.bin")
            val r = downloader().download(DownloadRequest(server.url("/big").toString(), target, maxBytes = 1000))
            assertTrue(r is DownloadResult.Failure && r.reason == DownloadFailure.TOO_LARGE)
            assertFalse(target.exists())
        }

    @Test
    fun emptyContentLengthIsReportedAsEmptyWithoutLeavingTarget() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Length", "0"))
            val target = File(temp.root, "empty.bin")
            val r = downloader().download(DownloadRequest(server.url("/e").toString(), target))
            assertTrue(r is DownloadResult.Failure && r.reason == DownloadFailure.EMPTY)
            assertFalse(target.exists())
        }

    @Test
    fun httpErrorStatusMapsToHttpErrorFailure() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(503))
            val target = File(temp.root, "err.bin")
            val r = downloader().download(DownloadRequest(server.url("/err").toString(), target))
            assertTrue(r is DownloadResult.Failure && r.reason == DownloadFailure.HTTP_ERROR)
        }

    @Test
    fun redirectLoopIsBoundedAndLeavesNoTargetFile() =
        runBlocking {
            repeat(12) { i -> server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/hop$i").toString())) }
            val target = File(temp.root, "loop.bin")
            val r = downloader().download(DownloadRequest(server.url("/start").toString(), target))
            assertTrue(r is DownloadResult.Failure)
            assertFalse(target.exists())
        }

    @Test
    fun redirectOutsideAllowListIsBlockedBeforeSecondHop() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/evil").toString()))
            val target = File(temp.root, "redir.bin")
            val r = downloader(allow = { !it.endsWith("/evil") }).download(DownloadRequest(server.url("/ok").toString(), target))
            assertTrue(r is DownloadResult.Failure && r.reason == DownloadFailure.INVALID_URL)
            assertEquals(1, server.requestCount)
        }

    @Test
    fun chunkedUnknownLengthUsesSingleStreamAndWritesFullFile() =
        runBlocking {
            val body = ByteArray(80_000) { (it % 127).toByte() }
            server.dispatcher = streamDispatcher(body, supportRange = false)
            val target = File(temp.root, "chunked.dat")
            val progress = mutableListOf<DownloadProgress>()
            val r = downloader().download(DownloadRequest(server.url("/chunk").toString(), target, connections = 4), { progress.add(it) })
            assertTrue("expected success, got $r", r is DownloadResult.Success)
            assertTrue(r is DownloadResult.Success && r.bytes == body.size.toLong() && r.connections == 1)
            assertTrue(target.readBytes().contentEquals(body))
            assertFalse(File(target.absolutePath + ".part").exists())
            assertTrue(progress.isNotEmpty())
        }

    @Test
    fun chunkedStreamExceedingMaxBytesAbortsAndDeletesPartFile() =
        runBlocking {
            val body = ByteArray(64 * 1024) { it.toByte() }
            // chunked 让 Content-Length 缺失，只能边下边计数到 maxBytes 触发上限
            server.dispatcher =
                object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = MockResponse().setResponseCode(200).setChunkedBody(Buffer().write(body), 2048)
                }
            val target = File(temp.root, "huge.bin")
            val r = downloader().download(DownloadRequest(server.url("/h").toString(), target, connections = 1, maxBytes = 4096L))
            assertTrue("expected TOO_LARGE, got $r", r is DownloadResult.Failure && r.reason == DownloadFailure.TOO_LARGE)
            assertFalse(target.exists())
            assertFalse(File(target.absolutePath + ".part").exists())
        }

    @Test
    fun singleConnectionDownloadWritesExactBytes() =
        runBlocking {
            val body = ByteArray(100_000) { (it % 31).toByte() }
            server.dispatcher = streamDispatcher(body, supportRange = false)
            val target = File(temp.root, "single-out.dat")
            val r = downloader().download(DownloadRequest(server.url("/single.dat").toString(), target, connections = 1))
            assertTrue("expected success, got $r", r is DownloadResult.Success)
            assertEquals(body.size.toLong(), target.length())
            assertFalse(File(target.absolutePath + ".part").exists())
        }

    private fun streamDispatcher(
        body: ByteArray,
        supportRange: Boolean,
    ) = object : okhttp3.mockwebserver.Dispatcher() {
        override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
            val range = request.getHeader("Range")
            if (supportRange && range != null && range.startsWith("bytes=")) {
                val parts = range.removePrefix("bytes=").split("-")
                val start = parts[0].toLongOrNull() ?: 0L
                val end = parts.getOrNull(1)?.toLongOrNull()?.coerceAtMost(body.size - 1L) ?: (body.size - 1L)
                if (start > end || start >= body.size) return MockResponse().setResponseCode(416)
                val slice = body.copyOfRange(start.toInt(), (end + 1).toInt())
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Length", slice.size.toString())
                    .setHeader("Content-Range", "bytes $start-$end/undefined")
                    .setBody(Buffer().write(slice))
            }
            val resp = MockResponse().setResponseCode(200).setBody(Buffer().write(body))
            if (!supportRange && range == null) return resp
            return resp.setHeader("Content-Length", body.size.toString())
        }
    }

    @Test
    fun streamSingleEmptyBodyAndDispositionFilenameAreHandled() =
        runBlocking {
            // 第一次返回 200（ranged=false, length=200 探测读到 200）随后 streamSingle 拉到的正文为 0 字节
            var call = 0
            server.dispatcher =
                object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        call++
                        if (call == 1) return MockResponse().setResponseCode(200).setHeader("Content-Length", "100").setBody("")
                        return MockResponse().setResponseCode(200).setHeader("Content-Length", "0").setBody("")
                    }
                }
            val target = File(temp.root, "empty-stream.bin")
            val r = downloader().download(DownloadRequest(server.url("/empty2").toString(), target, connections = 1))
            assertTrue("expected EMPTY, got $r", r is DownloadResult.Failure && r.reason == DownloadFailure.EMPTY)
            assertFalse(target.exists())

            server.dispatcher =
                object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Disposition", "attachment; filename=\"report-final.pdf\"")
                            .setBody("hello pdf content")
                }
            val named = File(temp.root, "named.bin")
            val r2 = downloader().download(DownloadRequest(server.url("/download").toString(), named, connections = 1))
            assertTrue("expected success with suggested name, got $r2", r2 is DownloadResult.Success && r2.suggestedName == "report-final.pdf")
        }

    @Test
    fun parseContentRangeAndSegmentPlanningBoundaries() {
        assertEquals(12345L, SegmentedDownloader.parseContentRangeTotal("bytes 0-0/12345"))
        assertNull(SegmentedDownloader.parseContentRangeTotal("bytes 0-0/*"))
        assertNull(SegmentedDownloader.parseContentRangeTotal(null))
        val segs = SegmentedDownloader.planSegments(100L, 3)
        assertEquals(100L, segs.last().endInclusive + 1)
        assertEquals(0L, SegmentedDownloader.planSegments(0L, 4).single().endInclusive)
        assertEquals(1, SegmentedDownloader.connectionsFor(1024, 8))
    }

    @Test
    fun durableFilesPureJvmAtomicWriteAndReplace() {
        val nested = File(temp.root, "a/b/c/target.json")
        DurableFiles.writeAtomically(nested, "{\"v\":1}")
        assertEquals("{\"v\":1}", nested.readText())
        DurableFiles.writeAtomically(nested, "{\"v\":2}")
        assertEquals("{\"v\":2}", nested.readText())
        assertFalse(File(nested.absolutePath + ".tmp").exists())

        val tmpFile = File(temp.root, "manual.tmp")
        tmpFile.writeText("manual-body")
        DurableFiles.replaceFile(tmpFile, nested)
        assertEquals("manual-body", nested.readText())
        assertFalse(tmpFile.exists())

        val dirTarget = File(temp.root, "nonempty-dir").apply { mkdirs() }
        File(dirTarget, "keep.txt").writeText("keep")
        val t2 = File(temp.root, "t2.tmp").apply { writeText("x") }
        try {
            DurableFiles.replaceFile(t2, dirTarget)
            fail("expected exception when replacing non-empty directory")
        } catch (_: Exception) {
            assertTrue(File(dirTarget, "keep.txt").isFile)
        }
    }

    @Test
    fun fileTypeSnifferRecognizesHeadersAndRewritesUnknownExtension() {
        assertEquals("jpg", FileTypeSniffer.sniff(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))?.extension)
        assertEquals("bmp", FileTypeSniffer.sniff(byteArrayOf('B'.code.toByte(), 'M'.code.toByte(), 10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))?.extension)
        assertEquals("webp", FileTypeSniffer.sniff("RIFF0000WEBP".toByteArray())?.extension)
        assertEquals("avif", FileTypeSniffer.sniff("0000ftypavif".toByteArray())?.extension)
        assertEquals("heic", FileTypeSniffer.sniff("0000ftypmif1".toByteArray())?.extension)
        assertEquals("mov", FileTypeSniffer.sniff("0000ftypqt  ".toByteArray())?.extension)
        assertEquals("m4v", FileTypeSniffer.sniff("0000ftypM4V ".toByteArray())?.extension)
        assertEquals("mp4", FileTypeSniffer.sniff("0000ftypisom".toByteArray())?.extension)
        assertEquals("mkv", FileTypeSniffer.sniff(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()))?.extension)
        assertEquals("avi", FileTypeSniffer.sniff("RIFF0000AVI ".toByteArray())?.extension)
        assertEquals("flv", FileTypeSniffer.sniff(byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1))?.extension)
        assertEquals("ogg", FileTypeSniffer.sniff("OggS".toByteArray())?.extension)
        assertEquals("flac", FileTypeSniffer.sniff("fLaC".toByteArray())?.extension)
        assertEquals("wav", FileTypeSniffer.sniff("RIFF0000WAVE".toByteArray())?.extension)
        assertEquals("aac", FileTypeSniffer.sniff(byteArrayOf(0xFF.toByte(), 0xF1.toByte()))?.extension)
        assertEquals("mp3", FileTypeSniffer.sniff(byteArrayOf(0xFF.toByte(), 0xFB.toByte()))?.extension)
        assertEquals("zip", FileTypeSniffer.sniff(byteArrayOf(0x50, 0x4B, 0x03, 0x04))?.extension)
        assertEquals("txt", FileTypeSniffer.sniff("hello world 中文文本\n第二行".toByteArray(Charsets.UTF_8))?.extension)
        assertNull(FileTypeSniffer.sniff(byteArrayOf(0, 1, 2, 3, 0, 4)))
        assertNull(FileTypeSniffer.sniff(ByteArray(0)))

        val noMark =
            object : java.io.InputStream() {
                override fun read(): Int = -1

                override fun markSupported(): Boolean = false
            }
        assertNull(FileTypeSniffer.sniff(noMark))
        val head = FileTypeSniffer.readHead(ByteArrayInputStream("GIF89a".toByteArray()), 10)
        assertNotNull(head)
        assertEquals("GIF89a", String(head!!))
        assertNull(FileTypeSniffer.readHead(ByteArrayInputStream(ByteArray(0))))

        assertEquals("a.png", FileTypeSniffer.applyExtension("a.bin", "png"))
        assertEquals("photo.jpg", FileTypeSniffer.applyExtension("photo.jpg", "png"))
        assertEquals(".bin.png", FileTypeSniffer.applyExtension(".bin", "png"))
        assertEquals("noext.txt", FileTypeSniffer.applyExtension("noext", "txt"))
    }

    @Test
    fun lrcParserAndCleanupPoliciesBehavePurely() {
        val parsed = LrcParser.parse("[00:02.50]第二句\n[00:01]第一句 [00:03.005]重复\n[ti:标题]\n[00:04]   \n")
        assertEquals(3, parsed.size)
        assertEquals(1000L to "第一句 重复", parsed[0])
        assertEquals(2500L, parsed[1].first)
        assertEquals("第二句", parsed[1].second)
        assertEquals(3005L, parsed[2].first)
        assertEquals("第一句 重复", parsed[2].second)

        assertEquals(BackupCleanupDecision.SHRED_TARGET, decideFailureCleanup(true))
        assertEquals(BackupCleanupDecision.NOTHING, decideFailureCleanup(false))
        assertEquals(BackupCleanupDecision.SHRED_TARGET, decideCancellationCleanup(committed = false, targetExists = true))
        assertEquals(BackupCleanupDecision.NOTHING, decideCancellationCleanup(committed = true, targetExists = true))
    }
}
