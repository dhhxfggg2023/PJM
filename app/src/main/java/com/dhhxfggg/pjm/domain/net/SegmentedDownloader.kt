package com.dhhxfggg.pjm.domain.net

import com.dhhxfggg.pjm.domain.ai.search.PublicOnlyDns
import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * @property url 地址；必须是 http/https 且通过 [WebUrlGuard]（下载器内强制校验，调用方绕不过去）
 * @property target 落盘位置；所在目录不存在时自动创建
 * @property connections 期望的分段数；实际段数还会受文件大小约束（见 [MIN_SEGMENT_BYTES]）
 * @property maxBytes 体积上限；超过直接失败，不落半截文件
 * @property resume 是否复用上一次中断留下的进度
 */
data class DownloadRequest(
    val url: String,
    val target: File,
    val connections: Int = DEFAULT_CONNECTIONS,
    val maxBytes: Long = MAX_BYTES,
    val resume: Boolean = true,
) {
    companion object {
        const val DEFAULT_CONNECTIONS = 4

        /** 上限 8：再多不会更快，只会把服务端当成压测对象 */
        const val MAX_CONNECTIONS = 8

        /** 3 GB：手机上再大的单文件没有实际意义，而写满存储的后果是整机不可用 */
        const val MAX_BYTES = 3L * 1024 * 1024 * 1024

        /** 小于这个尺寸不切段：握手与元数据的开销会超过并行带来的收益 */
        const val MIN_SEGMENT_BYTES = 1024L * 1024
    }
}

/**
 * 下载进度。
 *
 * @property downloaded 已写入字节数（分段时是各段之和）
 * @property total 总字节数；未知时为 0（服务端没给 Content-Length）
 */
data class DownloadProgress(
    val downloaded: Long,
    val total: Long,
) {
    /** 0f..1f；总长未知时返回 0（界面据此显示不确定进度条） */
    val fraction: Float
        get() = if (total > 0) (downloaded.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
}

/** 失败原因。分类型而不是只给一句话：调用方要据此决定「要不要提示用户改地址」 */
enum class DownloadFailure {
    /** 地址不合法（非 http/https、内网、带凭据、太长） */
    INVALID_URL,

    /** 服务端回了非 2xx */
    HTTP_ERROR,

    /** 连不上 / 超时 / 写到一半断了 */
    NETWORK,

    /** 超过 [DownloadRequest.maxBytes] */
    TOO_LARGE,

    /** 服务端说这个文件是空的 */
    EMPTY,
}

/** 一次下载的结果 */
sealed interface DownloadResult {
    /**
     * @property connections 实际用了几个连接（1 表示没用上分段）
     * @property suggestedName 服务端给的或从地址里推出来的文件名；推不出来时为 null
     */
    data class Success(
        val file: File,
        val bytes: Long,
        val connections: Int,
        val suggestedName: String?,
    ) : DownloadResult

    data class Failure(
        val reason: DownloadFailure,
        val detail: String? = null,
    ) : DownloadResult {
        /** 给用户看的一句话；[detail] 只在有具体信息时附上 */
        fun message(): String = detail ?: reason.describe()
    }
}

/** 失败原因的默认说明；拼在设置页与聊天回执里，不出现英文枚举名 */
fun DownloadFailure.describe(): String =
    when (this) {
        DownloadFailure.INVALID_URL -> "地址不可用（只支持 http/https，且不能是内网或本机地址）"
        DownloadFailure.HTTP_ERROR -> "服务器拒绝了这次下载"
        DownloadFailure.NETWORK -> "网络中断，下载没有完成"
        DownloadFailure.TOO_LARGE -> "文件超过上限，已中止"
        DownloadFailure.EMPTY -> "服务器说这个文件是空的"
    }

/**
 * 分段下载器：一个文件切成几段、并行拉取、可断点续传。
 *
 * ### 为什么不是「开 N 个线程各下一部分」这么简单
 * 有三件事必须同时成立，否则下下来的文件是坏的，而且**看起来跟成功一样**：
 *  1. **服务端真的支持 Range**。不支持时它会对带 Range 头的请求回 200 + 整个文件体；
 *     这时候把响应当成某一段写进去，文件就错了。所以要先用一个 1 字节的探测请求确认 206。
 *  2. **压缩会毁掉字节偏移**。Content-Encoding: gzip 之后，Range 指的是压缩流的字节，
 *     不是原文。所以每个请求都显式要求 identity 编码。
 *  3. **续传必须先确认远端没变**。中途版本换了，续传会把两份内容的片段拼在一起 ——
 *     文件能打开，内容是乱码。所以用 ETag/Last-Modified/总长做一致性判断，不一致就从头来。
 *
 * ### 续传的粒度
 * 进度记在目标文件旁边的「<文件名>.download」（JSON）里，按段记「这段写了多少」。
 * 进程被杀时最多丢掉**正在写的那一段**的进度 —— 已完成的段不受影响。
 * 记成每段一个临时文件也能做到更细，但那样多一遍合并复制（大文件等于写两遍 IO），不值。
 *
 * ### 取消
 * 循环里每读一块就检查一次协程是否被取消。阻塞读本身打断不了，
 * 但单次读有 60 秒超时兜底，实际表现是「点了停止很快就停」。
 */
class SegmentedDownloader(
    client: OkHttpClient = defaultClient(),
    /**
     * 「这个地址能不能下载」的判定。
     *
     * 生产环境永远是 [WebUrlGuard.check]（拦回环、内网、带凭据的地址）。
     * 参数化出来只为**测试**：MockWebServer 只能监听 127.0.0.1，
     * 而 WebUrlGuard 正确地拒绝回环，于是「分段下载正常路径」的用例
     * 根本发不出请求 —— 那 9 条用例因此长期失败。
     *
     * 不给这个口子，测试只能改为打真实站点或放宽 WebUrlGuard；
     * 后者等于拆掉真正的安全边界。默认值即生产行为，调用方不传时完全不变。
     */
    private val guard: (String) -> WebUrlGuard.Verdict = WebUrlGuard::check,
    /**
     * 额外的地址准入检查：入口地址与每一跳重定向都必须通过，默认全部放行。
     *
     * 更新模块用它把地址限制在固定白名单（GitHub 自家域名）内，同时保留本类的
     * Range 探测、分段续传、ETag 一致性与进度记录 —— 这份逻辑只有这一处所有者。
     */
    private val allowUrl: (String) -> Boolean = { true },
) {
    // 跳转由 [probe] 手动跟（OkHttp 自动跳转不再过 WebUrlGuard，公网 302 到内网就能绕过）。
    private val client = client.newBuilder().followRedirects(false).build()

    /**
     * 开始下载。
     *
     * @param onProgress 进度回调；**可能在任意后台线程**被调用，
     *   实现方自己负责线程安全（界面走 StateFlow 更新即可）
     * @return 成功或失败；**取消不在这里体现** —— 协程取消会原样抛出去，
     *   让调用方区分「用户点了停止」与「下载失败」
     */
    suspend fun download(
        request: DownloadRequest,
        onProgress: (DownloadProgress) -> Unit = {},
    ): DownloadResult =
        withContext(Dispatchers.IO) {
            val verdict = guard(request.url)
            if (verdict !is WebUrlGuard.Verdict.Ok) {
                return@withContext DownloadResult.Failure(
                    reason = DownloadFailure.INVALID_URL,
                    detail = verdict.describe(),
                )
            }
            if (!allowUrl(verdict.url.toString())) {
                return@withContext DownloadResult.Failure(
                    reason = DownloadFailure.INVALID_URL,
                    detail = "下载地址不在允许列表内",
                )
            }
            val url = verdict.url
            request.target.parentFile?.let { if (!it.isDirectory) it.mkdirs() }

            val probe =
                try {
                    probe(url)
                } catch (e: IOException) {
                    return@withContext DownloadResult.Failure(e.failureKind(), e.message)
                }
            val resolvedUrl = probe.url
            val total = probe.total
            if (total != null && total > request.maxBytes) {
                return@withContext DownloadResult.Failure(
                    reason = DownloadFailure.TOO_LARGE,
                    detail = "文件 " + total + " 字节，超过上限 " + request.maxBytes,
                )
            }
            if (total == 0L) return@withContext DownloadResult.Failure(DownloadFailure.EMPTY)

            try {
                // 总长未知（分块传输）或不支持 Range：只能一条连接顺序拉，续传也无从谈起。
                if (total == null || !probe.ranged) {
                    return@withContext streamSingle(resolvedUrl, request, probe, onProgress)
                }
                return@withContext streamSegmented(resolvedUrl, request, total, probe, onProgress)
            } catch (e: IOException) {
                // 取消时底层 socket 会被 cancel() 打断并表现为 IOException；
                // 必须先恢复取消语义，不能把它伪装成「下载失败」。
                currentCoroutineContext().ensureActive()
                PjmLogger.w(TAG, "下载失败：" + url, e)
                DownloadResult.Failure(e.failureKind(), e.message)
            }
        }

    // ---- 探测 ----

    /** 探测结果 */
    private class Probe(
        /** 跟随重定向之后的最终地址；后续探测与分段都用它，不能再用入口地址 */
        val url: HttpUrl,
        /** 支持 Range 且拿得到总长 */
        val ranged: Boolean,
        val total: Long?,
        val etag: String?,
        val disposition: String?,
    )

    /**
     * 用 1 字节的 Range 探测。
     *
     * 拿到 206 说明服务端支持分段，Content-Range 里带着总长；
     * 拿到 200 说明它忽略了 Range —— 那这一次响应就是**整个文件**，
     * 直接关掉、改走单连接，不必再发一次请求去确认。
     */
    private suspend fun probe(startUrl: HttpUrl): Probe {
        var url = startUrl
        var redirects = 0
        while (true) {
            val request =
                Request
                    .Builder()
                    .url(url)
                    // 只要 1 字节：这是一次能力探测，不是为了取内容
                    .header("Range", "bytes=0-0")
                    .header("Accept-Encoding", "identity")
                    .get()
                    .build()
            val probe: Probe? =
                client.awaitCall(request) { response ->
                    if (response.code in REDIRECT_CODES) {
                        if (++redirects > MAX_REDIRECTS) throw IOException("重定向次数过多")
                        val location = response.header("Location") ?: throw IOException("重定向缺少 Location")
                        val next = url.resolve(location) ?: throw IOException("重定向目标无法解析")
                        if (!allowUrl(next.toString())) {
                            throw UnsafeRedirectException("重定向目标不在允许列表内")
                        }
                        // 每一跳都重新过闸门：入口地址合法不代表跳转目标合法。
                        when (val verdict = guard(next.toString())) {
                            is WebUrlGuard.Verdict.Ok -> url = verdict.url
                            is WebUrlGuard.Verdict.Rejected -> throw UnsafeRedirectException(verdict)
                        }
                        return@awaitCall null
                    }
                    val disposition = response.header("Content-Disposition")
                    val etag = response.header("ETag") ?: response.header("Last-Modified")
                    if (response.code == HTTP_PARTIAL) {
                        val total = parseContentRangeTotal(response.header("Content-Range"))
                        return@awaitCall Probe(url = url, ranged = total != null, total = total, etag = etag, disposition = disposition)
                    }
                    if (!response.isSuccessful) throw HttpStatusException(response.code)
                    // 200：服务端忽略了 Range。contentLength 可能为 -1（分块传输）。
                    val length = response.body?.contentLength()?.takeIf { it >= 0 }
                    return@awaitCall Probe(url = url, ranged = false, total = length, etag = etag, disposition = disposition)
                }
            if (probe != null) return probe
        }
    }

    // ---- 单连接 ----

    /**
     * 一条连接顺序拉完。
     *
     * 写进临时文件再改名：中途失败时目标文件要么不存在、要么是上一次的完整文件，
     * 不会留下一个「看起来下完了」的半截文件（这类文件最容易被当成完整的去打开）。
     */
    private suspend fun streamSingle(
        url: HttpUrl,
        request: DownloadRequest,
        probe: Probe,
        onProgress: (DownloadProgress) -> Unit,
    ): DownloadResult {
        val temp = File(request.target.parentFile, request.target.name + PART_SUFFIX)
        val throttler = ProgressThrottle()
        var written = 0L
        val req =
            Request
                .Builder()
                .url(url)
                .header("Accept-Encoding", "identity")
                .get()
                .build()
        val tooLarge =
            client.awaitCall(req) { response ->
                if (!response.isSuccessful) throw HttpStatusException(response.code)
                val body = response.body ?: throw IOException("响应没有正文")
                val total = body.contentLength().takeIf { it >= 0 } ?: probe.total ?: 0L
                body.byteStream().use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            written += read
                            if (written > request.maxBytes) {
                                temp.delete()
                                return@awaitCall true
                            }
                            output.write(buffer, 0, read)
                            if (throttler.shouldEmit()) onProgress(DownloadProgress(written, total))
                        }
                    }
                }
                false
            }
        if (tooLarge) return DownloadResult.Failure(DownloadFailure.TOO_LARGE, null)
        if (written == 0L) {
            temp.delete()
            return DownloadResult.Failure(DownloadFailure.EMPTY)
        }
        val replace = com.dhhxfggg.pjm.domain.util.DurableFiles::replaceFile
        val moved = runCatching { replace(temp, request.target) }.isSuccess
        if (!moved && !temp.renameTo(request.target)) {
            // 改名失败（跨分区、目标被占用）：退回复制，别把已经下好的内容丢掉
            temp.copyTo(request.target, overwrite = true)
            temp.delete()
        }
        onProgress(DownloadProgress(written, written))
        return DownloadResult.Success(
            file = request.target,
            bytes = written,
            connections = 1,
            suggestedName = DownloadNames.suggest(url, probe.disposition),
        )
    }

    // ---- 分段 ----

    /**
     * 切段并行下载。
     *
     * 先用 setLength 把目标文件撑到总长：每段在自己的偏移上写，
     * 互不重叠，也就不需要锁。续传时按 meta 里记的「每段写了多少」接着写。
     */
    private suspend fun streamSegmented(
        url: HttpUrl,
        request: DownloadRequest,
        total: Long,
        probe: Probe,
        onProgress: (DownloadProgress) -> Unit,
    ): DownloadResult {
        val metaFile = metaFileOf(request.target)
        val segments = planSegments(total, connectionsFor(total, request.connections))

        // 续传：URL、总长、ETag 三者都一致才算数。
        // 少比一项就可能把两次不同内容拼在一起 —— 后果是文件能打开、内容是坏的。
        val resumed = if (request.resume) readMeta(metaFile) else null
        val reusable =
            resumed != null &&
                resumed.url == url.toString() &&
                resumed.total == total &&
                resumed.etag == probe.etag &&
                resumed.written.size == segments.size &&
                request.target.isFile &&
                request.target.length() == total
        val written = if (reusable) resumed.written.copyOf() else LongArray(segments.size)

        val partMarker = File(request.target.parentFile, request.target.name + PART_SUFFIX)
        // 先落未完成标记再 setLength(total)：进程被杀时目标长度等于 total，只有该标记能证明未完成。
        partMarker.writeText("")
        RandomAccessFile(request.target, "rw").use { it.setLength(total) }

        val done = AtomicLong(written.sum())
        val throttler = ProgressThrottle()
        val writtenLock = Any()
        val metaLock = Any()

        fun persist() {
            val snapshot = synchronized(writtenLock) { written.copyOf() }
            synchronized(metaLock) {
                writeMeta(metaFile, url.toString(), probe.etag, total, snapshot)
            }
        }

        // 开工前先落一次盘：上一次的进度若对不上会被这里覆盖成 0
        persist()

        try {
            coroutineScope {
                segments
                    .map { segment ->
                        async(Dispatchers.IO) {
                            val finish =
                                streamSegment(
                                    url = url,
                                    segment = segment,
                                    target = request.target,
                                    already = written[segment.index],
                                    maxBytes = request.maxBytes,
                                    onProgressBytes = { bytes ->
                                        val sum =
                                            synchronized(writtenLock) {
                                                written[segment.index] = bytes
                                                written.sum()
                                            }
                                        if (throttler.shouldEmit()) {
                                            onProgress(DownloadProgress(sum, total))
                                        }
                                    },
                                )
                            synchronized(writtenLock) { written[segment.index] = finish }
                            val sum = done.addAndGet(finish)
                            if (throttler.shouldEmit()) onProgress(DownloadProgress(sum, total))
                            persist()
                        }
                    }.awaitAll()
            }
        } catch (cancel: CancellationException) {
            // 取消前把已经写下的进度落盘：下次续传从断点继续，而不是从 0 重来。
            persist()
            partMarker.delete()
            throw cancel
        } catch (e: IOException) {
            // 已完成的段要留住：下次续传从它们之后开始
            persist()
            partMarker.delete()
            throw e
        }

        val size = request.target.length()
        if (size != total) throw IOException("下载完成但长度不对：" + size + " != " + total)
        metaFile.delete()
        partMarker.delete()
        onProgress(DownloadProgress(total, total))
        return DownloadResult.Success(
            file = request.target,
            bytes = total,
            connections = segments.size,
            suggestedName = DownloadNames.suggest(url, probe.disposition),
        )
    }

    /**
     * 拉一段。
     *
     * 每段自己开一个 [RandomAccessFile]：同一个句柄在多线程里先 seek 再 write
     * 不是一次原子操作，两个线程可能互相把对方的写位置带偏 ——
     * 表现是文件长度对、内容错位，而且只在并发时才复现。
     */
    private suspend fun streamSegment(
        url: HttpUrl,
        segment: Segment,
        target: File,
        already: Long,
        maxBytes: Long,
        onProgressBytes: (Long) -> Unit = {},
    ): Long {
        if (already >= segment.size) return already
        var written = already
        var attempt = 0
        while (true) {
            try {
                return streamSegmentOnce(url, segment, target, written, maxBytes, onProgressBytes)
            } catch (e: IOException) {
                // 瞬时断流很常见（移动网络切换、服务端限流）。重试两次，
                // 每次从**当前写入位置**续 —— 已写的字节不重下。
                currentCoroutineContext().ensureActive()
                if (attempt >= MAX_RETRIES) throw e
                attempt++
                PjmLogger.w(TAG, "分段下载中断，重试第 " + attempt + " 次：" + e.message)
                delay(RETRY_DELAY_MS * attempt)
            }
        }
    }

    private suspend fun streamSegmentOnce(
        url: HttpUrl,
        segment: Segment,
        target: File,
        already: Long,
        maxBytes: Long,
        onProgressBytes: (Long) -> Unit = {},
    ): Long {
        val from = segment.start + already
        val request =
            Request
                .Builder()
                .url(url)
                .header("Range", "bytes=" + from + "-" + segment.endInclusive)
                // 见类注释第 2 条：压缩会毁掉字节偏移
                .header("Accept-Encoding", "identity")
                .get()
                .build()
        return client.awaitCall(request) { response ->
            if (response.code == HTTP_OK) throw IOException("服务端不支持断点续传（对 Range 请求回了 200）")
            if (response.code != HTTP_PARTIAL) throw HttpStatusException(response.code)
            val body = response.body ?: throw IOException("响应没有正文")
            var written = already
            RandomAccessFile(target, "rw").use { file ->
                file.seek(from)
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (written < segment.size) {
                        currentCoroutineContext().ensureActive()
                        val want = minOf(buffer.size.toLong(), segment.size - written).toInt()
                        val read = input.read(buffer, 0, want)
                        if (read <= 0) break
                        written += read
                        if (written > maxBytes) throw IOException("超过体积上限")
                        file.write(buffer, 0, read)
                        onProgressBytes(written)
                    }
                }
            }
            if (written < segment.size) throw IOException("这一段的连接提前结束了")
            return@awaitCall written
        }
    }

    // ---- 元数据 ----

    private fun metaFileOf(target: File): File = File(target.parentFile, target.name + META_SUFFIX)

    private class DownloadMeta(
        val url: String,
        val etag: String?,
        val total: Long,
        val written: LongArray,
    )

    /** 读断点信息；读不懂就当没有（一个坏文件不该让用户被迫重下整份内容） */
    private fun readMeta(file: File): DownloadMeta? {
        val raw = runCatching { file.readText() }.getOrNull() ?: return null
        val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val url = (root["url"] as? JsonPrimitive)?.contentOrNull ?: return null
        val total = (root["total"] as? JsonPrimitive)?.longOrNull ?: return null
        val written =
            (root["written"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }
                ?.toLongArray()
                ?: return null
        return DownloadMeta(url, (root["etag"] as? JsonPrimitive)?.contentOrNull, total, written)
    }

    /**
     * 写断点信息。
     *
     * 写临时文件再改名：断点文件本身只用来加速，但**半截的它**会被读成
     * 「这一段写了 N 字节」而 N 是假的 —— 下次续传就会跳过没写的数据。
     */
    private fun writeMeta(
        file: File,
        url: String,
        etag: String?,
        total: Long,
        written: LongArray,
    ) {
        val text =
            buildJsonObject {
                put("url", JsonPrimitive(url))
                put("etag", JsonPrimitive(etag))
                put("total", JsonPrimitive(total))
                put("written", buildJsonArray { written.forEach { add(JsonPrimitive(it)) } })
            }.toString()
        val temp = File(file.parentFile, file.name + ".tmp")
        runCatching {
            temp.writeText(text)
            if (file.exists()) file.delete()
            temp.renameTo(file)
        }
    }

    companion object {
        private const val TAG = "SegmentedDownloader"

        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
        private const val MAX_REDIRECTS = 5

        private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)

        private const val BUFFER_SIZE = 64 * 1024
        private const val MAX_RETRIES = 2
        private const val RETRY_DELAY_MS = 400L

        const val META_SUFFIX = ".download"

        const val PART_MARKER_SUFFIX = ".part"

        private const val PART_SUFFIX = ".part"

        fun hasIncompleteMarker(target: File): Boolean = File(target.parentFile, target.name + PART_MARKER_SUFFIX).exists()

        fun defaultClient(): OkHttpClient =
            OkHttpClient
                .Builder()
                .dns(PublicOnlyDns()) // 只解析到公网地址，封堵 DNS rebinding / 别名指向内网
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()

        /**
         * 实际开几段。
         *
         * 按 [DownloadRequest.MIN_SEGMENT_BYTES] 反推：一个 2 MB 的文件切成 8 段，
         * 每段 256 KB，握手成本就已经超过并行收益了。
         */
        internal fun connectionsFor(
            total: Long,
            requested: Int,
        ): Int {
            val bySize = (total / DownloadRequest.MIN_SEGMENT_BYTES).toInt().coerceAtLeast(1)
            return requested.coerceIn(1, DownloadRequest.MAX_CONNECTIONS).coerceAtMost(bySize)
        }

        /** 把 [total] 字节均分成至多 [connections] 段（末段吃掉除不尽的余数） */
        internal fun planSegments(
            total: Long,
            connections: Int,
        ): List<Segment> {
            val count = connections.coerceIn(1, DownloadRequest.MAX_CONNECTIONS)
            if (total <= 0) return listOf(Segment(0, 0, 0))
            val chunk = (total + count - 1) / count
            val out = mutableListOf<Segment>()
            var start = 0L
            var index = 0
            while (start < total) {
                val end = minOf(start + chunk - 1, total - 1)
                out.add(Segment(index++, start, end))
                start = end + 1
            }
            return out
        }

        /**
         * 从 Content-Range 头里取总长（形如 bytes 0-0/12345）。
         *
         * 总长写成 * 表示未知 —— 返回 null，调用方退回单连接。
         */
        internal fun parseContentRangeTotal(header: String?): Long? =
            header
                ?.substringAfter('/')
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > 0 }

        /** 进度节流：每 200ms 最多回调一次 —— 64 KB 一块的回调频率会让界面每帧重组好几次 */
        private class ProgressThrottle {
            private var last = 0L

            fun shouldEmit(): Boolean {
                val now = System.currentTimeMillis()
                if (now - last < 200L) return false
                last = now
                return true
            }
        }
    }
}

/** 一段：闭区间字节范围 [start, endInclusive] */
internal data class Segment(
    val index: Int,
    val start: Long,
    val endInclusive: Long,
) {
    val size: Long get() = endInclusive - start + 1
}

/**
 * 服务端回了非 2xx。
 *
 * 单独一个类型而不是普通 IOException：失败原因要分得开 ——
 * 「地址写错了 / 文件不存在」和「网络断了」对用户是两个完全不同的下一步，
 * 都报成「网络中断」会让人一直在查网络。
 */
private class HttpStatusException(
    val code: Int,
) : IOException("HTTP " + code)

/** 跳转目标被 [WebUrlGuard] 拒绝；与普通网络中断分开报 */
private class UnsafeRedirectException(
    message: String,
) : IOException(message) {
    constructor(verdict: WebUrlGuard.Verdict.Rejected) : this("重定向到不安全的地址：" + verdict.describe())
}

/**
 * 把 OkHttp 调用挂起到协程上：取消时 cancel() 会真正打断阻塞读，
 * 而不是让用户点了停止之后还卡在 socket 上等超时。
 */
private suspend fun Call.await(): Response =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    if (continuation.isActive) {
                        continuation.resume(response)
                    } else {
                        response.close()
                    }
                }
            },
        )
    }

/**
 * 执行一次 OkHttp 请求并把响应交给 [block]，整个期间协程取消都会 cancel() 这次调用。
 *
 * 只在 `await()` 里监听取消是不够的：响应返回之后，读响应体仍是阻塞 IO；
 * 不把取消接到 [Call.cancel] 上，用户点取消后还会卡在 socket 上直到超时。
 */
private suspend fun <T> OkHttpClient.awaitCall(
    request: Request,
    block: suspend (Response) -> T,
): T =
    coroutineScope {
        val call = newCall(request)
        val job = currentCoroutineContext()[Job]
        val handle = job?.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        try {
            call.await().use { response -> block(response) }
        } finally {
            handle?.dispose()
        }
    }

/** 异常 → 失败原因 */
private fun IOException.failureKind(): DownloadFailure =
    when (this) {
        is HttpStatusException -> DownloadFailure.HTTP_ERROR
        is UnsafeRedirectException -> DownloadFailure.INVALID_URL
        else -> DownloadFailure.NETWORK
    }

/** 拒绝原因的一句话说明（给用户看） */
internal fun WebUrlGuard.Verdict.describe(): String =
    when (this) {
        is WebUrlGuard.Verdict.Ok -> "地址可用"
        is WebUrlGuard.Verdict.Rejected ->
            when (reason) {
                WebUrlGuard.Reason.SCHEME -> "只支持 http/https 地址"
                WebUrlGuard.Reason.CREDENTIALS -> "地址里不能带用户名密码"
                WebUrlGuard.Reason.TOO_LONG -> "地址太长"
                WebUrlGuard.Reason.PRIVATE_HOST -> "不能下载内网或本机地址"
                WebUrlGuard.Reason.QUERY_TOO_LONG -> "地址里带了太多内容"
            }
    }
