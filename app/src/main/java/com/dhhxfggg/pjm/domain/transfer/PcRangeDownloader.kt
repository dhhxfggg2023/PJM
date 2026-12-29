package com.dhhxfggg.pjm.domain.transfer

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 从电脑取回文件的断点续传下载器（独立协作者，避免 PcLinkClient 继续膨胀）：
 * - 本地已有部分分片且小于预期大小时带 Range: bytes=start- 请求；
 * - 服务端回 206 则追加并累加偏移，回 200 则截断重写，回 416 则丢弃分片从 0 重下一次；
 * - 新电脑工具会回 X-PJM-Server-Auth（必须校验通过），旧电脑工具不回该头则兼容放行；
 * - 必须校验 Content-Length / 预期总大小一致才返回，绝不把半截文件当成完整文件。
 */
internal class PcRangeDownloader(
    private val base: String,
    private val authClient: TransferAuthClient,
    private val activeConnections: ActiveConnectionRegistry,
) {
    fun download(
        pathAndQuery: String,
        target: File,
        expectedSize: Long?,
        onBytes: (Long) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val existing = if (target.isFile) target.length() else 0L
        val startFrom = if (expectedSize != null && expectedSize > 0L && existing > 0L && existing < expectedSize) existing else 0L
        runOnce(pathAndQuery, target, startFrom, expectedSize, onBytes, isCancelled, allowRestart = true)
    }

    private fun runOnce(
        pathAndQuery: String,
        target: File,
        wantFrom: Long,
        expectedSize: Long?,
        onBytes: (Long) -> Unit,
        isCancelled: () -> Boolean,
        allowRestart: Boolean,
    ) {
        val conn = URL(base + pathAndQuery).openConnection() as HttpURLConnection
        val guard = activeConnections.track(DisconnectableHttpConnection(conn))
        conn.connectTimeout = 8000
        conn.readTimeout = 30000
        conn.requestMethod = "GET"
        val signed = authClient.sign("GET", pathAndQuery)
        signed?.applyTo(conn)
        authClient.applyLegacyTo(conn)
        if (wantFrom > 0L) conn.setRequestProperty("Range", "bytes=$wantFrom-")
        try {
            val code = conn.responseCode
            if (code == 416 && wantFrom > 0L && allowRestart) {
                target.delete()
                if (isCancelled()) error("已取消")
                return runOnce(pathAndQuery, target, 0L, expectedSize, onBytes, isCancelled, false)
            }
            if (code == 401) {
                throw TransferUploadException(TransferErrorKind.FATAL_AUTH, TransferErrorPolicy.describeAuthError(conn.getHeaderField("X-PJM-Server-Time")))
            }
            if (code != 200 && code != 206) error("HTTP $code")
            signed?.let { authClient.verifyCompatibleServerHeader(it, conn.getHeaderField(TransferHmac.HEADER_SERVER_AUTH)) }
            val append = code == 206 && wantFrom > 0L
            val baseOffset = if (append) wantFrom else 0L
            val total = conn.contentLengthLong
            var read = 0L
            target.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                FileOutputStream(target, append).buffered(256 * 1024).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                        read += n
                        onBytes(baseOffset + read)
                        if (isCancelled()) error("已取消")
                    }
                }
            }
            val expectedBody =
                when {
                    total >= 0L -> total
                    expectedSize != null && expectedSize > baseOffset -> expectedSize - baseOffset
                    else -> null
                }
            if (expectedBody == null) error("电脑端没有报告文件长度，无法确认文件是否完整，已放弃保存")
            if (read != expectedBody) error("文件大小不一致：期望 $expectedBody，实际 $read")
            val finalLen = target.length()
            if (expectedSize != null && expectedSize >= 0L && finalLen != expectedSize) {
                throw IOException("文件大小不一致：期望 $expectedSize，实际 $finalLen")
            }
        } finally {
            activeConnections.untrack(guard)
            conn.disconnect()
        }
    }
}
