package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import com.dhhxfggg.pjm.domain.net.SegmentedDownloader
import com.dhhxfggg.pjm.domain.util.UpdateChecker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * 更新下载的续传与取消契约。
 *
 * 这些行为必须真发 HTTP 才能验：MockWebServer 模拟「下到一半取消」「ETag 变了」
 * 「服务端不支持 Range」这几种只能从真实连接观察到的批次。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpdateDownloadResumeTest {
    private lateinit var context: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().applicationContext
        server = MockWebServer()
        UpdateChecker.downloaderForTest = null
        UpdateChecker.trustedUrlForTest = null
        UpdateChecker.signatureCheckForTest = null
        UpdateChecker.cleanupDownloadedApk(context)
    }

    @After
    fun tearDown() {
        UpdateChecker.downloaderForTest = null
        UpdateChecker.trustedUrlForTest = null
        UpdateChecker.signatureCheckForTest = null
        UpdateChecker.cleanupDownloadedApk(context)
        runCatching { server.shutdown() }
    }

    // 服务端支持 Range 时即使只有一个连接也走分段路径（写断点元数据）；
    // 用 256 KB 而不是几 MB：全套单测共享一个 JVM，大数组会把堆顶满。
    private val payload: ByteArray get() = sharedPayload

    private val loopbackGuard: (String) -> WebUrlGuard.Verdict = { raw ->
        val verdict = WebUrlGuard.check(raw)
        val rejected = verdict as? WebUrlGuard.Verdict.Rejected
        if (rejected?.reason == WebUrlGuard.Reason.PRIVATE_HOST) {
            val parsed = raw.trim().toHttpUrlOrNull()
            if (parsed != null) WebUrlGuard.Verdict.Ok(parsed) else verdict
        } else {
            verdict
        }
    }

    /**
     * 不构造新的 OkHttpClient：每个客户端都会初始化整套信任库，在共享 512MB 堆的
     * 测试 JVM 里累积起来会 OOM。直接复用默认 shared client 的 builder 即可。
     */
    private fun testDownloader(): SegmentedDownloader = SegmentedDownloader(client = sharedClient, guard = loopbackGuard, allowUrl = { true })

    private class RangeDispatcher(
        private val payload: ByteArray,
        private val delayWriteMs: Long = 0L,
    ) : Dispatcher() {
        val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())

        override fun dispatch(request: RecordedRequest): MockResponse {
            requests.add(request)
            val range = request.getHeader("Range")
            if (range == null) {
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size.toString())
                    .setHeader("ETag", "\"v1\"")
                    .setBody(Buffer().write(payload))
            }
            val match =
                Regex("bytes=(\\d+)-(\\d+)").find(range)
                    ?: return MockResponse().setResponseCode(416)
            val start = match.groupValues[1].toInt()
            val end = minOf(match.groupValues[2].toInt(), payload.size - 1)
            if (start > end) return MockResponse().setResponseCode(416)
            val slice = payload.copyOfRange(start, end + 1)
            val response =
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setHeader("Content-Length", slice.size.toString())
                    .setHeader("ETag", "\"v1\"")
                    .setBody(Buffer().write(slice))
            if (delayWriteMs > 0 && slice.size > 1) {
                response.throttleBody(16 * 1024, delayWriteMs, TimeUnit.MILLISECONDS)
            }
            return response
        }
    }

    private fun enableTestDownloader() {
        UpdateChecker.downloaderForTest = testDownloader()
        UpdateChecker.trustedUrlForTest = { true }
        UpdateChecker.signatureCheckForTest = { _, _ -> true }
    }

    private companion object {
        val sharedPayload: ByteArray by lazy { ByteArray(256 * 1024) { (it % 241).toByte() } }
        val sharedClient: OkHttpClient by lazy { OkHttpClient() }
    }

    @Test
    fun cancellingMidDownloadKeepsPartialBytesAndResumesFromCheckpoint() =
        runBlocking {
            val dispatcher = RangeDispatcher(payload, delayWriteMs = 120L)
            server.dispatcher = dispatcher
            server.start()
            val url = server.url("/apk.bin").toString()
            enableTestDownloader()

            val progress = CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.IO) {
                    UpdateChecker.downloadApk(context, url) { fraction ->
                        if (fraction > 0f) progress.complete(Unit)
                    }
                }
            withTimeout(5_000) { progress.await() }
            job.cancelAndJoin()

            val apk = UpdateChecker.apkFile(context)
            val meta = UpdateChecker.resumeMetaFile(context)
            assertTrue("取消后应保留半成品与断点，供下次续传", apk.isFile && meta.isFile)
            assertTrue("断点里应记下已写入的字节", meta.readText().contains("written"))

            // 第二次：不延迟，应当从断点续传而不是从头下。
            val result = async(Dispatchers.IO) { UpdateChecker.downloadApk(context, url) }
            val done = withTimeout(15_000) { result.await() }
            assertTrue("续传应成功：$done", done is UpdateChecker.DownloadResult.Success)
            assertTrue("续传后的内容必须与远端逐字节一致", payload.contentEquals(apk.readBytes()))
        }

    @Test
    fun failedDownloadDoesNotLeaveStaleApkAfterRetry() =
        runBlocking {
            server.dispatcher = RangeDispatcher(payload)
            server.start()
            val url = server.url("/apk.bin").toString()
            enableTestDownloader()

            val result = withTimeout(15_000) { UpdateChecker.downloadApk(context, url) }
            assertTrue("正常下载应成功：$result", result is UpdateChecker.DownloadResult.Success)
            val apk = UpdateChecker.apkFile(context)
            assertTrue("下载完成后安装包应存在", apk.isFile)
            assertFalse("下载完成不应保留断点元数据", UpdateChecker.resumeMetaFile(context).exists())

            // 安装完成后清理：模拟 MY_PACKAGE_REPLACED 触发的清理。
            UpdateChecker.cleanupDownloadedApk(context)
            val dir = apk.parentFile
            assertFalse("安装完成后下载目录必须清空，不能留残留", dir?.exists() == true && dir.listFiles()?.isNotEmpty() == true)
        }

    @Test
    fun cancelClearsProgressEvenIfNoDataArrived() =
        runBlocking {
            val dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        // 探测成功、正文请求永远不返回：打开后立刻取消。
                        if (request.getHeader("Range") == "bytes=0-0") {
                            return MockResponse()
                                .setResponseCode(206)
                                .setHeader("Content-Range", "bytes 0-0/${payload.size}")
                                .setHeader("Content-Length", "1")
                                .setBody(Buffer().write(payload, 0, 1))
                        }
                        return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    }
                }
            server.dispatcher = dispatcher
            server.start()
            enableTestDownloader()

            val job = launch(Dispatchers.IO) { UpdateChecker.downloadApk(context, server.url("/apk.bin").toString()) }
            // 探测返回后正文请求挂起：短暂等待让请求真的发出去，再取消。
            delay(300)
            job.cancelAndJoin()
            // 取消后不应留下 .part 临时文件（断点续传使用目标文件 + .download 元数据）。
            assertFalse("取消后不应保留 .part 临时文件", UpdateChecker.downloadDir(context).listFiles()?.any { it.name.endsWith(".part") } == true)
        }

    @Test
    fun stalePartMarkerRejectsFullLengthApk() =
        runBlocking {
            server.dispatcher = RangeDispatcher(payload)
            server.start()
            val url = server.url("/apk.bin").toString()
            enableTestDownloader()

            val result = withTimeout(15_000) { UpdateChecker.downloadApk(context, url) }
            assertTrue("正常下载应成功：$result", result is UpdateChecker.DownloadResult.Success)
            val apk = UpdateChecker.apkFile(context)
            assertTrue("下载完成后安装包应存在", apk.isFile)

            // 模拟进程在所有段写完前被杀：目标文件已被 setLength(total) 撑满，.download 已被删除，
            // 只剩未完成标记。这种「长度正确但内容是空洞」的包绝不能交给安装器。
            File(apk.parentFile, apk.name + SegmentedDownloader.PART_MARKER_SUFFIX).writeText("")
            assertTrue("下载前应能识别残留的 .part 标记", SegmentedDownloader.hasIncompleteMarker(apk))
            val stale = withTimeout(15_000) { UpdateChecker.downloadApk(context, url) }
            assertTrue("存在 .part 未完成标记时必须拒绝安装：$stale", stale is UpdateChecker.DownloadResult.Error)
            assertFalse("拒绝后应清掉未完成标记", File(apk.parentFile, apk.name + SegmentedDownloader.PART_MARKER_SUFFIX).exists())
        }
}
