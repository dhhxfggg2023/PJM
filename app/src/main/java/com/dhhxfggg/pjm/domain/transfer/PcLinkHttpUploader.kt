package com.dhhxfggg.pjm.domain.transfer

import java.io.File
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL

/** HTTP 上传回退路径与流式 GET 通道（从 PcLinkClient 拆出的协作者，保持单文件职责与体积可控） */
internal object PcLinkHttpUploader {
    fun openGetStream(
        base: String,
        authClient: TransferAuthClient,
        activeConnections: ActiveConnectionRegistry,
        path: String,
    ): Reader {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 20000
        conn.requestMethod = "GET"
        val signed = authClient.sign("GET", path)
        signed?.applyTo(conn)
        authClient.applyLegacyTo(conn)
        val code = conn.responseCode
        if (code == 401) {
            conn.disconnect()
            throw TransferUploadException(TransferErrorKind.FATAL_AUTH, TransferErrorPolicy.describeAuthError(conn.getHeaderField("X-PJM-Server-Time")))
        }
        if (code != 200) {
            conn.disconnect()
            error("HTTP $code")
        }
        signed?.let { authClient.verifyCompatibleServerHeader(it, conn.getHeaderField(TransferHmac.HEADER_SERVER_AUTH)) }
        val raw = java.io.InputStreamReader(conn.inputStream.buffered(), Charsets.UTF_8)
        return object : java.io.FilterReader(raw) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    conn.disconnect()
                }
            }
        }
    }

    fun upload(
        base: String,
        authClient: TransferAuthClient,
        activeConnections: ActiveConnectionRegistry,
        category: String,
        date: String,
        name: String,
        uuid: String,
        file: File,
        index: Int,
        total: Int,
        isCancelled: () -> Boolean,
        onBytes: (Long) -> Unit,
        enc: (String) -> String,
    ): Boolean {
        val length = file.length()
        val querySuffix = "?cat=" + enc(category) + "&date=" + enc(date) + "&name=" + enc(name) + "&uuid=" + enc(uuid)
        val pathAndQuery = "/api/pc/upload" + querySuffix
        val conn = URL(base + pathAndQuery).openConnection() as HttpURLConnection
        val guard = activeConnections.track(DisconnectableHttpConnection(conn))
        conn.connectTimeout = 8000
        conn.readTimeout = 60000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        conn.setRequestProperty("X-PJM-Index", index.toString())
        conn.setRequestProperty("X-PJM-Total", total.toString())
        val signed = authClient.sign("POST", pathAndQuery)
        signed?.applyTo(conn)
        authClient.applyLegacyTo(conn)
        conn.setFixedLengthStreamingMode(length)
        try {
            var sent = 0L
            conn.outputStream.buffered(256 * 1024).use { out ->
                file.inputStream().buffered(256 * 1024).use { input ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (isCancelled()) error("已取消")
                        val n = input.read(buffer)
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                        sent += n
                        onBytes(sent)
                    }
                }
            }
            if (sent != length) error("读取长度不一致：$length → $sent")
            val code = conn.responseCode
            val text = (if (code == 200) conn.inputStream else conn.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            signed?.let { authClient.verifyCompatibleServerHeader(it, conn.getHeaderField(TransferHmac.HEADER_SERVER_AUTH)) }
            return authClient.parseUploadReply(code, text, conn.getHeaderField("X-PJM-Server-Time"))
        } finally {
            activeConnections.untrack(guard)
            conn.disconnect()
        }
    }
}
