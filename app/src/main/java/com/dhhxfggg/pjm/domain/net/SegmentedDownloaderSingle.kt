package com.dhhxfggg.pjm.domain.net

import com.dhhxfggg.pjm.domain.util.DurableFiles
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.File
import java.io.IOException

internal suspend fun SegmentedDownloader.streamSingle(
    url: HttpUrl,
    request: DownloadRequest,
    probe: Probe,
    onProgress: (DownloadProgress) -> Unit,
): DownloadResult {
    val temp = File(request.target.parentFile, request.target.name + SegmentedDownloader.PART_SUFFIX)
    val throttler = ProgressThrottle()
    var written = 0L
    val req =
        applyHeaders(Request.Builder().url(url).header("Accept-Encoding", "identity"), request).get().build()
    client.awaitCall(req) { response ->
        if (!response.isSuccessful) throw HttpStatusException(response.code)
        val body = response.body ?: throw IOException("响应没有正文")
        val total = body.contentLength().takeIf { it >= 0 } ?: probe.total ?: 0L
        body.byteStream().use { input ->
            temp.outputStream().use { output ->
                val buffer = ByteArray(SegmentedDownloader.BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    written += read
                    if (written > request.maxBytes) break
                    output.write(buffer, 0, read)
                    if (throttler.shouldEmit()) onProgress(DownloadProgress(written, total))
                }
            }
        }
    }
    if (written > request.maxBytes || written == 0L) {
        temp.delete()
        return DownloadResult.Failure(if (written > request.maxBytes) DownloadFailure.TOO_LARGE else DownloadFailure.EMPTY, null)
    }
    if (runCatching { DurableFiles.replaceFile(temp, request.target) }.isFailure && !temp.renameTo(request.target)) {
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
