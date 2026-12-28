package com.dhhxfggg.pjm.domain.transfer

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

data class PcFolder(
    val category: String,
    val date: String,
    val count: Int,
    val size: Long,
) {
    val key: String get() = "$category|$date"
}

data class PcState(
    val root: String,
    val fs: String,
    val free: Long,
    val total: Long,
    val writable: Boolean,
    val folders: List<PcFolder>,
    val task: PcTask?,
)

data class PcTask(
    val active: Boolean,
    val done: Int,
    val total: Int,
    val bytes: Long,
    val speed: Long,
    val skipped: Int,
    val failed: Int,
    val error: String?,
    /** 本次传输的总平均速度 = 累计字节 / 累计耗时；与瞬时 speed 并列显示 */
    val avgSpeed: Long = 0L,
)

data class PcFile(
    val name: String,
    val size: Long,
    val date: String,
)

/** 快速通道（8789 裸 TCP）的字节级读取器；抽成独立类便于单测（#260）。两条硬性约定：
 * 1. 响应头按字节读（中文 UTF-8 字节数>字符数，按字符读会卡到超时）；
 * 2. body 必须按字节读满 Content-Length（少读一字节下个请求就当残留字节是响应头，协议错位）。 */
internal class FastChannelReader(
    private val input: java.io.InputStream,
) {
    /**
     * 读一行 ASCII 响应头（每字符对应一字节）。
     *
     * @return 去掉结尾 CRLF 的一行；流已结束且没有读到任何字符时返回 null；
     *   流已结束但读到过部分内容时返回已读到的内容（不丢弃）。
     */
    fun readAsciiLine(): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\r'.code) {
                // 行尾是 CRLF：吃掉 LF
                input.read()
                return sb.toString()
            }
            sb.append(c.toChar())
        }
    }

    /**
     * 按字节精确读满 len 字节。
     *
     * @return 实际读到的字节数（小于 len 表示对端提前断开）
     */
    fun readFully(
        buffer: ByteArray,
        len: Int,
    ): Int {
        var read = 0
        while (read < len) {
            val n = input.read(buffer, read, len - read)
            if (n <= 0) break
            read += n
        }
        return read
    }
}

/**
 * 电脑端 PJM-Link 工具（127.0.0.1:8788，经 adb reverse 打通）的客户端。
 * 手机是驱动方：状态、文件夹清单、逐个文件下载都由这里发起。
 */
class PcLinkClient(
    private val base: String = "http://127.0.0.1:8788",
    /**
     * 与电脑端共享的传输令牌。每次开启传输服务由 TransferViewModel 重新生成，
     * PC 端经 adb 读取同一个文件后校验；不传时保持旧行为（单测/老协议）。
     */
    private val authTokenProvider: () -> String? = { null },
) {
    private fun authHeader(): String? = authTokenProvider()?.takeIf { it.isNotBlank() }

    // 快速上传通道：PC 端在 8789 开了裸 TCP 接收器，专门服务大量小文件推送。
    // 裸 TCP 的每请求开销与整体吞吐都明显优于逐个走 HTTP 请求，
    // 全部走 adb reverse 隧道，不消耗手机流量。快速通道不可用时自动回退到 8788。
    private val fastBase = base.replace(":8788", ":8789")
    private val fastHost: String get() = java.net.URI(fastBase).host
    private val fastPort: Int get() =
        java.net
            .URI(fastBase)
            .port
            .takeIf { it > 0 } ?: 8789

    fun state(): PcState? =
        runCatching {
            val obj = JSONObject(get("/api/pc/state"))
            val dirs = obj.optJSONArray("folders")
            val folders = ArrayList<PcFolder>()
            if (dirs != null) {
                for (i in 0 until dirs.length()) {
                    val f = dirs.getJSONObject(i)
                    folders.add(PcFolder(f.optString("cat"), f.optString("date"), f.optInt("count"), f.optLong("size")))
                }
            }
            val disk = obj.optJSONObject("disk")
            // PC 端 PJM-Link 在 /api/pc/state 里把拉取进度放在 `push` 键下，
            // 手机端只读 `task` —— 于是「电脑端拉取」的进度永远是 null、界面永远不显示。
            // 两个键都认（新 PC 端用 push，老响应用 task），方法签名与返回类型不变。
            val taskObj = obj.optJSONObject("task") ?: obj.optJSONObject("push")
            val task =
                taskObj?.let {
                    PcTask(
                        active = it.optBoolean("active"),
                        done = it.optInt("done"),
                        total = it.optInt("total"),
                        bytes = it.optLong("bytes"),
                        speed = it.optLong("speedBps"),
                        skipped = it.optInt("skipped"),
                        failed = it.optInt("failed"),
                        error = it.optString("error").takeIf { e -> e.isNotBlank() && e != "null" },
                    )
                }
            PcState(
                root = obj.optString("root"),
                fs = disk?.optString("fs").orEmpty(),
                free = disk?.optLong("free") ?: 0L,
                total = disk?.optLong("total") ?: 0L,
                writable = disk?.optBoolean("writable") ?: false,
                folders = folders,
                task = task,
            )
        }.getOrNull()

    fun files(
        category: String,
        date: String,
    ): List<PcFile> =
        runCatching {
            val arr = org.json.JSONArray(get("/api/pc/files?cat=" + enc(category) + "&date=" + enc(date)))
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                PcFile(o.optString("name"), o.optLong("size"), date)
            }
        }.getOrDefault(emptyList())

    /**
     * 开始让电脑端把手机文件拉过去（手机端只负责下发任务+看进度）。
     *
     * [dates] 为空 = 全部；否则只传这些日期（yyyy-MM-dd）的文件，支持任意多选。
     */
    fun startPull(
        category: String,
        dates: List<String>,
    ): Boolean =
        runCatching {
            val arr = org.json.JSONArray()
            dates.forEach { arr.put(it) }
            val body =
                JSONObject()
                    .put("category", category)
                    .put("dates", arr)
                    .toString()
            post("/api/pc/pull", body).contains("\"ok\":true")
        }.getOrDefault(false)

    fun stopPull(): Boolean = runCatching { post("/api/pc/stop", "{}").contains("\"ok\":true") }.getOrDefault(false)

    /** 快速通道的一条长连接：多个文件复用同一条 TCP，避免每条建连开销 */
    private class FastConn(
        val socket: java.net.Socket,
        val out: java.io.OutputStream,
        val input: java.io.InputStream,
    ) {
        private val reader = FastChannelReader(input)

        /** 读一行 ASCII 响应头（每字符对应一字节） */
        fun readAsciiLine(): String? = reader.readAsciiLine()

        /** 按字节精确读满 len 字节；返回实际读到的字节数 */
        fun readFully(
            buffer: ByteArray,
            len: Int,
        ): Int = reader.readFully(buffer, len)
    }

    @Volatile
    private var fastConn: FastConn? = null

    /** 正在阻塞读写的大文件连接（HTTP 上传/取回）；关闭时一并中止，阻塞调用立刻抛异常 */
    private val activeConnections = ActiveConnectionRegistry()

    /** 立刻打断当前所有传输：关快速通道长连接 + 关阻塞中的 HTTP 连接（停止/离开页面时用） */
    fun abortActive() {
        closeFastConn()
        activeConnections.abortAll()
    }

    /** 快速通道长连接的互斥锁：保护取出/建立/关闭（无锁 read-modify-write 会让并发上传交错写同一 socket，#114）。 */
    private val fastConnLock = Any()

    /** 取当前连接；没有则建一条并记下（整个过程在锁内） */
    private fun acquireFastConn(): FastConn? =
        synchronized(fastConnLock) {
            fastConn ?: openFastConn().also { fastConn = it }
        }

    /** 关闭并清空当前连接（整个过程在锁内） */
    private fun closeFastConn() {
        synchronized(fastConnLock) {
            runCatching { fastConn?.socket?.close() }
            fastConn = null
        }
    }

    /** 打开快速通道连接；PC 端没有该服务时返回 null，调用方回退到 HTTP */
    private fun openFastConn(): FastConn? =
        runCatching {
            val socket = java.net.Socket()
            socket.connect(java.net.InetSocketAddress(fastHost, fastPort), 3000)
            socket.soTimeout = 60000
            socket.tcpNoDelay = true
            FastConn(
                socket,
                socket.getOutputStream().buffered(256 * 1024),
                socket.getInputStream().buffered(64 * 1024),
            )
        }.getOrNull()

    /**
     * 发到电脑：优先走 8789 裸 TCP 快速通道，不可用时回退到 8788 的 HttpListener。
     *
     * 快速通道协议（见 PJM-Link.ps1 的 PjmFastUpload）：定长二进制 body + 文本头，
     * 与 HTTP/1.1 兼容但由 C# 直接解析，绕开 Windows HTTP.sys 的每请求开销。
     * 全程走 adb reverse 隧道，不消耗手机流量。
     */
    fun upload(
        category: String,
        date: String,
        name: String,
        uuid: String,
        file: File,
        index: Int,
        total: Int,
        isCancelled: () -> Boolean,
        onBytes: (Long) -> Unit,
    ): Boolean {
        var conn = acquireFastConn()
        if (conn != null) {
            try {
                return uploadFast(conn, category, date, name, uuid, file, index, total, isCancelled, onBytes)
            } catch (e: Exception) {
                closeFastConn()
                if (isCancelled()) throw e
                // 旧连接可能已被对端关闭（工具重启）：重开一条再试一次
                conn = acquireFastConn()
                if (conn != null) {
                    try {
                        return uploadFast(conn, category, date, name, uuid, file, index, total, isCancelled, onBytes)
                    } catch (e2: Exception) {
                        closeFastConn()
                        throw e2
                    }
                }
            }
        }
        // 电脑端没有 8789 服务：回退到 HTTP 路径，保证兼容
        return uploadHttp(category, date, name, uuid, file, index, total, isCancelled, onBytes)
    }

    /** 在快速通道连接上上传单个文件，返回电脑端是否报告 skipped */
    private fun uploadFast(
        conn: FastConn,
        category: String,
        date: String,
        name: String,
        uuid: String,
        file: File,
        index: Int,
        total: Int,
        isCancelled: () -> Boolean,
        onBytes: (Long) -> Unit,
    ): Boolean {
        val length = file.length()

        // 头部值去掉 CR/LF，防止破坏协议；中文按 UTF-8 写入（PC 端同样按 UTF-8 解析）
        fun header(v: String) = v.replace("\r", "").replace("\n", "")
        val head =
            "POST / HTTP/1.1\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "Content-Length: " + length + "\r\n" +
                "X-PJM-Cat: " + header(category) + "\r\n" +
                "X-PJM-Date: " + header(date) + "\r\n" +
                "X-PJM-Name: " + header(name) + "\r\n" +
                "X-PJM-Uuid: " + header(uuid) + "\r\n" +
                "X-PJM-Index: " + index + "\r\n" +
                "X-PJM-Total: " + total + "\r\n" +
                (authHeader()?.let { "X-PJM-Token: " + header(it) + "\r\n" } ?: "") +
                "\r\n"
        conn.out.write(head.toByteArray(Charsets.UTF_8))
        var sent = 0L
        file.inputStream().buffered(256 * 1024).use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                if (isCancelled()) error("已取消")
                val n = input.read(buffer)
                if (n <= 0) break
                conn.out.write(buffer, 0, n)
                sent += n
                onBytes(sent)
            }
        }
        if (sent != length) error("读取长度不一致：" + length + " → " + sent)
        conn.out.flush()

        // 读取响应：状态行 + 头 + 定长 body（必须读满，否则下个请求错位）。
        // body 一律按字节读再按 UTF-8 解码 —— Content-Length 是字节数，
        // 中文文件名的响应体字节数大于字符数，按字符读会卡到套接字超时。
        val status = conn.readAsciiLine() ?: error("快速通道无响应")
        if (!status.contains("200")) error("快速通道响应异常：" + status)
        var contentLength = 0
        while (true) {
            val line = conn.readAsciiLine() ?: error("快速通道响应头提前结束")
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toInt()
            }
        }
        val body = ByteArray(contentLength)
        val read = conn.readFully(body, contentLength)
        return String(body, 0, read, Charsets.UTF_8).contains("\"skipped\":true")
    }

    /** 原 HttpListener 上传路径（电脑端兼容 / 快速通道不可用时的回退） */
    private fun uploadHttp(
        category: String,
        date: String,
        name: String,
        uuid: String,
        file: File,
        index: Int,
        total: Int,
        isCancelled: () -> Boolean,
        onBytes: (Long) -> Unit,
    ): Boolean {
        val length = file.length()
        val conn =
            (
                URL(
                    base + "/api/pc/upload?cat=" + enc(category) +
                        "&date=" + enc(date) + "&name=" + enc(name) + "&uuid=" + enc(uuid),
                ).openConnection() as HttpURLConnection
            )
        // 登记到可打断集合：停止时断开底层 socket，阻塞在 write 上的上传立即醒来
        val guard = activeConnections.track(DisconnectableHttpConnection(conn))
        conn.connectTimeout = 8000
        conn.readTimeout = 60000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        conn.setRequestProperty("X-PJM-Index", index.toString())
        conn.setRequestProperty("X-PJM-Total", total.toString())
        authHeader()?.let { conn.setRequestProperty("X-PJM-Token", it) }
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
            if (sent != length) error("读取长度不一致：" + length + " → " + sent)
            val code = conn.responseCode
            val text =
                (if (code == 200) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    .orEmpty()
            if (code != 200) error("HTTP " + code + " " + text)
            return text.contains("\"skipped\":true")
        } finally {
            activeConnections.untrack(guard)
            conn.disconnect()
        }
    }

    /** 告诉电脑端这次推送结束（用于结束对端的「接收中」状态） */
    fun uploadDone(): Boolean {
        // 推送结束：关闭快速通道长连接，下次推送重新建连
        closeFastConn()
        return runCatching { post("/api/pc/uploaddone", "{}").contains("\"ok\":true") }.getOrDefault(false)
    }

    /**
     * 释放这条客户端持有的连接。
     *
     * 快速通道是裸 TCP 长连接，不受 HTTP 客户端超时管辖：不显式关掉的话，
     * 它要等对端断开或进程退出才释放。页面退出时调用它，
     * 避免「用户已经离开传输页，连接还挂着」。
     */
    fun close() {
        abortActive()
    }

    /**
     * 把一个文件下载到 target（先写 .part，再由调用方改名）。
     *
     * [isCancelled] 每写一块检查一次：用户点「停止」时能在当前文件的中途退出，
     * 而不是等整个文件传完 —— 大文件（几个 GB）等一整块就直接等于没法停。
     *
     * [expectedSize] 是电脑端清单里报的文件大小：电脑端不回 Content-Length 时，
     * 靠它判断文件有没有被截断（见下面的完整性校验）。
     */
    fun download(
        category: String,
        date: String,
        name: String,
        target: File,
        onBytes: (Long) -> Unit,
        isCancelled: () -> Boolean = { false },
        expectedSize: Long? = null,
    ) {
        val conn =
            (
                URL(base + "/api/pc/file?cat=" + enc(category) + "&date=" + enc(date) + "&name=" + enc(name))
                    .openConnection() as HttpURLConnection
            )
        val guard = activeConnections.track(DisconnectableHttpConnection(conn))
        conn.connectTimeout = 8000
        conn.readTimeout = 30000
        conn.requestMethod = "GET"
        // 取回方向同样必须带令牌：与上传、握手一致，电脑端按 X-PJM-Token 校验。
        // 少了它，取回这一路会被当成未授权（401），而上传却完全正常 ——
        // 表现就是「只能发不能收」，失败还只是一句没有原因的 HTTP 401。
        authHeader()?.let { conn.setRequestProperty("X-PJM-Token", it) }
        try {
            val code = conn.responseCode
            // 401 单独说一句：它几乎总是「电脑端与手机的令牌对不上」
            // （电脑端读到的是上一轮的令牌文件，或还没读到）。
            // 只报 "HTTP 401" 的话，用户完全不知道该看哪一边。
            if (code == 401) error("HTTP 401：传输令牌不匹配，请让电脑端重新读取令牌后重试")
            if (code != 200) error("HTTP " + code)
            val total = conn.contentLengthLong
            var read = 0L
            target.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                target.outputStream().buffered(256 * 1024).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                        read += n
                        onBytes(read)
                        if (isCancelled()) error("已取消")
                    }
                }
            }
            // 完整性校验：Content-Length 缺失（-1）时**不能**当成「无需校验」。
            // 条件写成 `total > 0 && read != total` 会漏掉这种情况：电脑端不回长度时整段校验被跳过，
            // 被截断的文件照样改名进了库 —— 之后既查不出问题，也无法再补全。
            // 没有长度就没法证明文件完整，只能拒绝：宁可这一次传输失败，
            // 也不能把半个文件当成完整的存进资源柜。
            val expected =
                when {
                    total >= 0L -> total
                    // 电脑端清单里的长度作为第二来源：只认正数 —— 0 意味着电脑端
                    // 根本没报这个字段（而不是「文件是空的」），拿它当期望值会误报。
                    expectedSize != null && expectedSize > 0L -> expectedSize
                    else -> null
                }
            if (expected == null) error("电脑端没有报告文件长度，无法确认文件是否完整，已放弃保存")
            if (read != expected) error("文件大小不一致：期望 " + expected + "，实际 " + read)
        } finally {
            activeConnections.untrack(guard)
            conn.disconnect()
        }
    }

    private fun get(path: String): String {
        val conn = (URL(base + path).openConnection() as HttpURLConnection)
        conn.connectTimeout = 1500
        conn.readTimeout = 8000
        conn.requestMethod = "GET"
        authHeader()?.let { conn.setRequestProperty("X-PJM-Token", it) }
        try {
            if (conn.responseCode != 200) error("HTTP " + conn.responseCode)
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun post(
        path: String,
        body: String,
    ): String {
        val conn = (URL(base + path).openConnection() as HttpURLConnection)
        conn.connectTimeout = 2500
        conn.readTimeout = 8000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        authHeader()?.let { conn.setRequestProperty("X-PJM-Token", it) }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode != 200) error("HTTP " + conn.responseCode)
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(value: String): String =
        java.net.URLEncoder
            .encode(value, "UTF-8")
            .replace("+", "%20")

    companion object {
        val DATE_FORMAT: SimpleDateFormat get() = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    }
}
