package com.dhhxfggg.pjm.domain.transfer

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.RejectedExecutionException

/**
 *
 *
 * 安全边界说明：回环地址**不按 UID 隔离**，同机任意应用都能连 127.0.0.1:8787。
 * 鉴权（S35 双认）：优先校验 X-PJM-Nonce / X-PJM-Timestamp / X-PJM-Auth（HMAC 挑战）并回证；
 * 未带 HMAC 头时兼容已发布 v2.3.6 发来的 X-PJM-Token 头（匹配才放行，URL ?token= 继续拒绝），否则 401。
 * `/api/hello` 保持开放，只报告端口与是否需要鉴权，便于 PC 端在拿令牌前先探测。
 * 令牌只防「同机其它应用误连/顺手抓一把」：回环地址不按 UID 隔离，能读应用外部私有目录的进程
 * 同样能读到令牌文件，因此本服务仍只适用于「通过 adb 隧道、设备上无可信疑虑」的场景，不是加密通道。
 */
class CabinetTransferServer(
    private val cabinetRoot: File,
    private val filesProvider: () -> List<FileEntity>,
    private val displayName: (FileEntity) -> String,
    private val preferredPort: Int = 8787,
    /**
     * 访问令牌提供者；返回 null 表示不鉴权（单元测试/旧行为）。
     * 手机端每次开启服务随机生成并写入外部私有目录，PC 通过 adb 读取后随请求带上。
     */
    private val authTokenProvider: () -> String? = { null },
    /**
     * 轻量清单提供者（S37）：常驻内存只放 CabinetManifestItem 而不是完整 FileEntity，
     * 避免十万级实体及其 contentHash/perceptualHash 字符串同时常驻吃内存。
     */
    private val lightweightProvider: (() -> List<CabinetManifestItem>)? = null,
) {
    constructor(
        cabinetRoot: File,
        lightweightProvider: () -> List<CabinetManifestItem>,
        preferredPort: Int = 8787,
        authTokenProvider: () -> String? = { null },
    ) : this(
        cabinetRoot = cabinetRoot,
        filesProvider = { emptyList() },
        displayName = { it.name },
        preferredPort = preferredPort,
        authTokenProvider = authTokenProvider,
        lightweightProvider = lightweightProvider,
    )

    private val authGuard = TransferAuthGuard()

    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    /** 清单与派生索引的一次性快照（只存轻量条目）。 */
    private class FileSnapshot(
        val list: List<CabinetManifestItem>,
        val byPath: Map<String, CabinetManifestItem>,
        val byCategory: Map<String, List<CabinetManifestItem>>,
    )

    @Volatile
    private var snapshot: FileSnapshot? = null

    private val snapshotLock = Any()

    private fun currentSnapshot(): FileSnapshot {
        val list: List<CabinetManifestItem> =
            lightweightProvider?.invoke() ?: filesProvider().map { entity ->
                CabinetManifestItem(
                    relativePath = entity.relativePath,
                    name = entity.name,
                    displayName = displayName(entity),
                    size = entity.size,
                    category = entity.category,
                    lastModified = entity.lastModified,
                    importedAt = entity.importedAt,
                )
            }
        val current = snapshot
        if (current != null && current.list === list) return current
        return synchronized(snapshotLock) {
            val again = snapshot
            if (again != null && again.list === list) return@synchronized again
            val byPath = HashMap<String, CabinetManifestItem>(list.size.coerceAtLeast(16))
            val byCategory = HashMap<String, MutableList<CabinetManifestItem>>()
            list.forEach { item ->
                byPath[item.relativePath] = item
                byCategory.getOrPut(item.category) { ArrayList() }.add(item)
            }
            val fresh = FileSnapshot(list, byPath, byCategory)
            snapshot = fresh
            fresh
        }
    }

    /**
     * 清单刷新后把索引作废，下次请求时重建。
     *
     * **刻意不在这里重建**：调用方（ViewModel）多半在主线程上刷新清单，
     * 四万条实体的哈希表在那儿建会卡掉一帧。作废即可 ——
     * 重建发生在下一个请求线程上，PC 端感知不到任何延迟。
     */
    fun refreshIndex() {
        snapshot = null
    }

    /** 按查询条件取候选清单；单分类直接命中分组索引，多分类或无分类返回全量引用不复制。 */
    private fun candidatesForQuery(query: Map<String, String>): List<CabinetManifestItem> {
        val snap = currentSnapshot()
        val cats = TransferManifestQuery.parseCategories(query)
        if (cats.size == 1) return snap.byCategory[cats.first()] ?: emptyList()
        return snap.list
    }

    @Volatile
    private var pool = newPool()

    private companion object {
        const val POOL_SIZE = 8
        const val MAX_LINE_CHARS = 8192
        const val PAGE_SIZE = 200
        const val MAX_FILES_PER_RESPONSE = 2000
    }

    private fun newPool() =
        java.util.concurrent.ThreadPoolExecutor(
            POOL_SIZE,
            POOL_SIZE,
            30L,
            java.util.concurrent.TimeUnit.SECONDS,
            // 有界队列让「只连不发」的客户端无法无限占用 fd；饱和时直接拒绝，
            // 由 accept 循环关闭该连接，避免 worker 全被慢连接占满后服务假死。
            java.util.concurrent.ArrayBlockingQueue(POOL_SIZE * 2),
            { r -> Thread(r, "pjm-transfer-worker").apply { isDaemon = true } },
        )

    @Volatile
    var isRunning: Boolean = false
        private set

    /** 传输层自身的最近错误：队列饱和等连接级失败也写在这里，UI 能据此判断是否要重试。 */
    @Volatile
    var lastTransferError: String? = null
        private set

    /**
     * 启动失败的原因（给界面直接显示的一句话）。
     *
     * 与 [lastTransferError] 分开：后者记的是技术原因（例如队列拒绝时的英文异常消息），
     * 这里的每一句都自成一体，可以原样显示给用户，不必再由界面拼接。
     */
    @Volatile
    var lastStartError: String? = null
        private set

    val port: Int
        get() = serverSocket?.localPort ?: preferredPort

    fun start(): Boolean {
        if (isRunning) return true
        lastTransferError = null
        lastStartError = null
        // 先建新池再关旧池：volatile 让 accept 循环看到的是完整的新池，
        // 不会在 stop/start 并发时拿到一个已关闭的旧池而直接退出。
        val previous = pool
        val replacement = if (previous.isShutdown) newPool() else previous
        pool = replacement
        if (previous !== replacement) runCatching { previous.shutdownNow() }
        val bind =
            runCatching {
                // 只绑回环：PC 端通过 adb forward 接 127.0.0.1:8787，
                // 同一 Wi-Fi/局域网的任何人都连不上这台手机。
                //
                // PC 端 adb forward 固定到 preferredPort；端口漂移会让手机显示「运行中」
                // 而电脑连到无人监听的端口。占用时直接失败，由 UI 提示用户处理。
                val loopback = java.net.InetAddress.getByName("127.0.0.1")
                ServerSocket(preferredPort, 50, loopback)
            }
        val socket = bind.getOrNull()
        if (socket == null) {
            // 绑定失败必须留下真实原因：原来是 `?: return false`，
            // lastTransferError 始终是 null，UI 只能显示「端口被占用」这一句固定文案。
            // 而实际还可能是权限不足、回环地址不可用等 —— 用户照着「端口被占用」
            // 去排查永远找不到症结。错误原文（含 BindException 的端口号）留给 UI 显示。
            val cause = bind.exceptionOrNull()
            val reason =
                cause?.message?.takeIf { it.isNotBlank() }
                    ?: cause?.javaClass?.simpleName
                    ?: "unknown"
            lastTransferError = reason
            lastStartError = describeBindFailure(cause, reason)
            PjmLogger.w("Transfer", "服务启动失败: " + reason, cause)
            return false
        }
        serverSocket = socket
        isRunning = true
        val accept =
            Thread({
                while (isRunning) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    // 入队前登记：排队等待 worker 的连接在 stop() 时同样要关闭，旧实现只登记已进入 handle 的连接
                    activeSockets.add(client)
                    val executor = pool
                    if (!isRunning || executor.isShutdown) {
                        runCatching { client.close() }
                        activeSockets.remove(client)
                        break
                    }
                    runCatching { client.soTimeout = 15000 }
                    val queued =
                        runCatching {
                            executor.execute {
                                runCatching { handle(client) }.onFailure { PjmLogger.w("Transfer", "request failed", it) }
                            }
                        }
                    if (queued.isFailure) {
                        // 队列饱和时连接必须关闭（否则 fd 一直挂着），日志与状态同时留痕供 UI 提示「传输服务忙」
                        val reason =
                            (queued.exceptionOrNull() as? RejectedExecutionException)?.message
                                ?: queued.exceptionOrNull()?.message
                                ?: "worker queue rejected"
                        lastTransferError = reason
                        PjmLogger.w("Transfer", "connection rejected: $reason")
                        runCatching { client.close() }
                    }
                }
            }, "pjm-transfer-accept")
        // 必须是守护线程：stop() 后 accept 可能还没醒，非守护线程会让 JVM/单测迟迟退不出
        accept.isDaemon = true
        acceptThread = accept
        accept.start()
        return true
    }

    /** 把绑定异常翻译成一句用户能看懂的话（端口占用最常见，但也可能是权限不足/回环不可用等，不能一律说成占用） */
    private fun describeBindFailure(
        cause: Throwable?,
        reason: String,
    ): String {
        // preferredPort 为 0 表示「随机端口」（单测用），此时没有端口号可言。
        val port = preferredPort
        return if (cause is java.net.BindException && port > 0) {
            "服务启动失败：端口 " + port + " 已被占用（" + reason + "）"
        } else {
            "服务启动失败：" + reason
        }
    }

    private val activeSockets = java.util.Collections.synchronizedSet(mutableSetOf<Socket>())

    fun stop() {
        isRunning = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        // 加锁快照再关：worker 同时在增删 activeSockets，直接遍历同步集合会抛 ConcurrentModificationException
        val open = synchronized(activeSockets) { activeSockets.toList() }
        activeSockets.clear()
        for (s in open) runCatching { s.close() }
        // 不关池会一直挂着 8 个线程：反复开关服务会把线程越堆越多
        runCatching { pool.shutdownNow() }
        // accept 线程也要 join：它阻塞在 accept() 上，只有关掉 socket 才会醒，不 join 会越堆越多
        val accept = acceptThread
        acceptThread = null
        runCatching { accept?.join(500L) }
    }

    private fun handle(socket: Socket) {
        activeSockets.add(socket)
        try {
            socket.use { client ->
                client.soTimeout = 15000
                val input = client.getInputStream().bufferedReader(Charsets.UTF_8)
                val requestLine = readLineLimited(input, MAX_LINE_CHARS) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                val target = parts[1]
                // 读掉请求头
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLineLimited(input, MAX_LINE_CHARS) ?: return
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
                }
                val out = BufferedOutputStream(client.getOutputStream())
                val path = target.substringBefore('?')
                val query = parseQuery(target.substringAfter('?', ""))
                val token = authTokenProvider()?.takeIf { it.isNotBlank() }
                // 数据端点必须过 HMAC 双向挑战（/api/hello 保持开放，供 PC 探测版本与鉴权能力）
                if (isTokenRequired(path) && token != null) {
                    if (!authGuard.verifyAndRecord(token, method, target, headers)) {
                        writeUnauthorized(out)
                        out.flush()
                        return
                    }
                } else {
                    authGuard.clearResponseProof()
                }
                // 回证：本连接刚认证通过时在最终响应头里带上 X-PJM-Server-Auth（连接局部，绝不跨连接共享）
                val proofHeader = authGuard.responseHeaderLine()

                when {
                    path == "/" || path == "/index.html" -> writeIndex(out, query, proofHeader)
                    path == "/file" || path == "/api/file" -> writeFile(out, method, query["path"].orEmpty(), headers["range"], proofHeader)
                    path == "/api/hello" -> writeHello(out, proofHeader)
                    path == "/api/files" -> writeFilesJson(out, query, proofHeader)
                    else -> writeText(out, 404, "text/plain; charset=utf-8", "404", proofHeader = proofHeader)
                }
                out.flush()
            }
        } finally {
            activeSockets.remove(socket)
        }
    }

    /** PC 工具握手：确认对面是 PJM 手机端，并拿到文件总数与实际监听端口 */
    private fun writeHello(
        out: OutputStream,
        proofHeader: String,
    ) {
        // port 是新增字段（只加不改）：老客户端忽略未知字段，新客户端可用它校验
        // adb forward 的目标端口是否真的是本服务，避免"页面运行中但连不上"的静默错配。
        // auth=1 告诉新客户端「必须带令牌」；老客户端忽略该字段（随后会收到 401）。
        val authRequired = authTokenProvider() != null
        val json =
            "{\"app\":\"pjm\",\"files\":" + currentSnapshot().list.size +
                ",\"port\":" + port + ",\"auth\":" + (if (authRequired) 1 else 0) + "}"
        writeText(out, 200, "application/json; charset=utf-8", json, proofHeader = proofHeader)
    }

    /** 文件清单（PC 工具据此决定拉哪些、跳过哪些）；支持 categories 多分类、from/to 时间与 offset 分页。 */
    private fun writeFilesJson(
        out: OutputStream,
        query: Map<String, String>,
        proofHeader: String,
    ) {
        val scoped = candidatesForQuery(query)
        val cats = TransferManifestQuery.parseCategories(query)
        val fromMs = query["from"]?.toLongOrNull() ?: 0L
        val toMs = query["to"]?.toLongOrNull() ?: 0L
        val limit = TransferManifestQuery.parseLimit(query)
        val offset = TransferManifestQuery.parseOffset(query)
        val json = StringBuilder(limit.coerceAtMost(MAX_FILES_PER_RESPONSE) * 160 + 2)
        json.append('[')
        var seen = 0
        var emitted = 0
        for (e in scoped) {
            if (!TransferManifestQuery.matches(e, cats, fromMs, toMs)) continue
            if (seen < offset) {
                seen++
                continue
            }
            if (emitted >= limit) break
            if (emitted > 0) json.append(',')
            emitted++
            val u = if (e.originUuid.isNotBlank()) e.originUuid else TransferIdentityStore.originUuidFor(cabinetRoot, e.relativePath)
            json
                .append("{\"p\":\"")
                .append(jsonEscape(e.relativePath))
                .append("\",\"n\":\"")
                .append(jsonEscape(e.displayName))
                .append("\",\"s\":")
                .append(e.size)
                .append(",\"m\":")
                .append(e.lastModified)
                .append(",\"i\":")
                .append(e.importedAt)
                .append(",\"u\":\"")
                .append(jsonEscape(u))
                .append("\",\"c\":\"")
                .append(jsonEscape(e.category))
                .append("\"}")
        }
        json.append(']')
        writeText(out, 200, "application/json; charset=utf-8", json.toString(), proofHeader = proofHeader)
    }

    private fun jsonEscape(value: String): String {
        val sb = java.lang.StringBuilder(value.length + 8)
        value.forEach { ch ->
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch < ' ') sb.append(' ') else sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun writeIndex(
        out: OutputStream,
        query: Map<String, String>,
        proofHeader: String,
    ) {
        val category = query["category"].orEmpty()
        val from = query["from"].orEmpty()
        val to = query["to"].orEmpty()
        val fromMs = parseDate(from) ?: 0L
        val toMs = parseDate(to)?.let { it + 86_399_999L } ?: 0L
        val scoped = candidatesForQuery(query)
        // 流式单遍筛选统计总量与当页条目：不再为分页复制一份全量 filtered 列表
        var totalCount = 0
        var totalBytes = 0L
        val wantedPage = (query["page"]?.toIntOrNull() ?: 0).coerceAtLeast(0)
        val matchedBefore = IntArray(1)
        val pageBuf = ArrayList<CabinetManifestItem>(PAGE_SIZE)
        for (entity in scoped) {
            val stamp = entity.stampMs
            if ((fromMs <= 0L || stamp >= fromMs) && (toMs <= 0L || stamp <= toMs)) {
                totalCount++
                totalBytes += entity.size
                if (totalCount > wantedPage * PAGE_SIZE && pageBuf.size < PAGE_SIZE) pageBuf.add(entity)
            }
        }
        matchedBefore[0] = 0
        val pageCount = if (totalCount == 0) 1 else (totalCount + PAGE_SIZE - 1) / PAGE_SIZE
        val page = wantedPage.coerceIn(0, pageCount - 1)
        val pageItems =
            if (wantedPage == page) {
                pageBuf
            } else {
                val skip = page * PAGE_SIZE
                var idx = 0
                scoped
                    .filter { e ->
                        val st = e.stampMs
                        (fromMs <= 0L || st >= fromMs) && (toMs <= 0L || st <= toMs)
                    }.drop(skip)
                    .take(PAGE_SIZE)
            }
        val body = StringBuilder()
        body.append("<!doctype html><html><head><meta charset='utf-8'>")
        body.append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
        body.append("<title>PJM 传输</title><style>")
        body.append("body{font-family:system-ui;background:#111;color:#eee;margin:0;padding:16px}")
        body.append("a{color:#8ab4f8;text-decoration:none}a:hover{text-decoration:underline}")
        body.append("input,select{background:#222;color:#eee;border:1px solid #444;padding:6px;border-radius:6px}")
        body.append("li{margin:2px 0;font-size:13px}.muted{color:#888;font-size:12px}")
        body.append("</style></head><body>")
        body.append("<h2>PJM 文件传输</h2>")
        body
            .append("<p class='muted'>共 ")
            .append(totalCount)
            .append(" 个文件 · ")
            .append(formatSize(totalBytes))
            .append("</p>")
        body.append("<form method='get' action='/'>").append("<select name='category'><option value=''>全部分类</option>")
        listOf("images" to "图片", "videos" to "视频", "bili_videos" to "B站视频", "audios" to "音频", "texts" to "文本", "pjm" to "PJM 容器", "others" to "其它").forEach { (key, label) ->
            body.append("<option value='").append(key).append("'")
            if (key == category) body.append(" selected")
            body.append(">").append(label).append("</option>")
        }
        body.append("</select> ")
        body.append("<input type='date' name='from' value='").append(escape(from)).append("'> ")
        body.append("<input type='date' name='to' value='").append(escape(to)).append("'> ")
        body.append("<button type='submit'>筛选</button></form><ul>")
        pageItems.forEach { entity ->
            body
                .append("<li><a href='/file?path=")
                .append(urlEncode(entity.relativePath))
                .append("'>")
                .append(escape(entity.displayName))
                .append("</a> <span class='muted'>")
                .append(formatSize(entity.size))
                .append("</span></li>")
        }
        val listQuery = "category=" + urlEncode(category) + "&from=" + urlEncode(from) + "&to=" + urlEncode(to)
        body
            .append("</ul><p class='muted'>第 ")
            .append(page + 1)
            .append(" / ")
            .append(pageCount)
            .append(" 页")
        if (page > 0) {
            body
                .append(" · <a href='/?")
                .append(listQuery)
                .append("&page=")
                .append(page - 1)
                .append("'>上一页</a>")
        }
        if (page < pageCount - 1) {
            body
                .append(" · <a href='/?")
                .append(listQuery)
                .append("&page=")
                .append(page + 1)
                .append("'>下一页</a>")
        }
        body.append("</p></body></html>")
        writeText(out, 200, "text/html; charset=utf-8", body.toString(), proofHeader = proofHeader)
    }

    private fun writeFile(
        out: OutputStream,
        method: String,
        relativePath: String,
        range: String?,
        proofHeader: String,
    ) {
        if (relativePath.isEmpty() || relativePath.contains("..") || relativePath.startsWith("/")) {
            writeText(out, 400, "text/plain; charset=utf-8", "bad path", proofHeader = proofHeader)
            return
        }
        val entity = currentSnapshot().byPath[relativePath]
        if (entity == null) {
            writeText(out, 404, "text/plain; charset=utf-8", "not found", proofHeader = proofHeader)
            return
        }
        val file = File(cabinetRoot, entity.relativePath)
        // 绝对路径会绕过 cabinetRoot 前缀；canonicalPath 同时挡住符号链接逃逸。
        val rootCanonical = cabinetRoot.canonicalPath
        val fileCanonical = file.canonicalPath
        if (
            !fileCanonical.startsWith(rootCanonical + File.separator) &&
            fileCanonical != rootCanonical
        ) {
            writeText(out, 400, "text/plain; charset=utf-8", "bad path", proofHeader = proofHeader)
            return
        }
        if (!file.exists() || !file.isFile) {
            writeText(out, 404, "text/plain; charset=utf-8", "missing on disk", proofHeader = proofHeader)
            return
        }
        val length = file.length()
        if (length == 0L) {
            // 0 字节文件也是有效资产，Range 请求不能把它一律当成越界。
            writeText(out, 200, "application/octet-stream", "", proofHeader = proofHeader)
            return
        }
        var start = 0L
        var end = length - 1
        var partial = false
        if (!range.isNullOrBlank() && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=").substringBefore(',').trim()
            val firstPart = spec.substringBefore('-').trim()
            val lastPart = spec.substringAfter('-', "").trim()
            when {
                // bytes=-N：最后 N 个字节（后缀范围必须单独处理，否则会返回整个文件）
                firstPart.isEmpty() && lastPart.isNotEmpty() -> {
                    val suffix = lastPart.toLongOrNull() ?: 0L
                    if (suffix > 0L) {
                        start = (length - suffix).coerceAtLeast(0L)
                        partial = true
                    }
                }
                firstPart.isNotEmpty() -> {
                    val a = firstPart.toLongOrNull()
                    if (a != null) {
                        start = a
                        lastPart.toLongOrNull()?.let { end = it.coerceAtMost(length - 1) }
                        partial = true
                    }
                }
            }
        }
        if (start >= length || (partial && end < start)) {
            // 416：范围不可满足必须明说，否则下载器会拿着 206 + 0 长度一直重试
            writeText(
                out = out,
                code = 416,
                contentType = "text/plain; charset=utf-8",
                body = "range not satisfiable",
                extraHeaders = "Content-Range: bytes */" + length + "\r\n",
                proofHeader = proofHeader,
            )
            return
        }
        val contentLength = (end - start + 1).coerceAtLeast(0L)
        val header = StringBuilder()
        header.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        header.append("Content-Type: application/octet-stream\r\n")
        header.append("Accept-Ranges: bytes\r\n")
        header.append("Content-Length: ").append(contentLength).append("\r\n")
        if (partial) {
            header
                .append("Content-Range: bytes ")
                .append(start)
                .append('-')
                .append(end)
                .append('/')
                .append(length)
                .append("\r\n")
        }
        header.append("Content-Disposition: attachment; filename*=UTF-8''").append(urlEncode(entity.displayName)).append("\r\n")
        header.append(proofHeader)
        header.append("Connection: close\r\n\r\n")
        out.write(header.toString().toByteArray(Charsets.UTF_8))
        if (method == "HEAD") return
        file.inputStream().use { stream ->
            var skipped = 0L
            while (skipped < start) {
                val s = stream.skip(start - skipped)
                if (s <= 0) break
                skipped += s
            }
            var remaining = contentLength
            val buffer = ByteArray(64 * 1024)
            while (remaining > 0) {
                val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
            // 边读边发时文件可能被并发改写，必须按实际写出的字节数记账，
            // （入库、清理、改名都可能）时，读循环会提前 break，PC 拿到的是**截断包**。
            // 此时响应头已发出，改不了状态码；至少记日志，绝不静默当成功。
            if (remaining != 0L) {
                PjmLogger.w(
                    "Transfer",
                    "文件在发送途中被改动，已中断: " + entity.relativePath +
                        " 期望 " + contentLength + " 字节，剩余 " + remaining,
                )
            }
        }
    }

    /** 需要令牌的路径：索引页与文件数据；握手/健康检查保持开放 */
    private fun isTokenRequired(path: String): Boolean =
        path == "/" ||
            path == "/index.html" ||
            path == "/file" ||
            path == "/api/file" ||
            path == "/api/files"

    private fun writeUnauthorized(out: OutputStream) {
        writeText(
            out = out,
            code = 401,
            contentType = "application/json; charset=utf-8",
            body = "{\"error\":\"auth\",\"upgrade\":1,\"hint\":\"请更新 PJM-Link（HMAC 挑战协议）\"}",
            extraHeaders = "WWW-Authenticate: PJM-Hmac\r\n",
        )
    }

    private fun writeText(
        out: OutputStream,
        code: Int,
        contentType: String,
        body: String,
        extraHeaders: String = "",
        proofHeader: String = "",
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head =
            "HTTP/1.1 " + statusText(code) + "\r\nContent-Type: " + contentType +
                "\r\nContent-Length: " + bytes.size + "\r\n" + extraHeaders + proofHeader +
                "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
    }

    /** 状态码必须写对：不管传什么都输出 "200 OK" 的话，PC 端会把 404 当成功 */
    private fun statusText(code: Int): String =
        when (code) {
            200 -> "200 OK"
            206 -> "206 Partial Content"
            400 -> "400 Bad Request"
            404 -> "404 Not Found"
            401 -> "401 Unauthorized"
            416 -> "416 Range Not Satisfiable"
            else -> code.toString()
        }

    /** 带长度上限的 readLine：超长直接返回 null（调用方放弃该请求），避免分配无上限的字符串 */
    private fun readLineLimited(
        reader: java.io.Reader,
        maxChars: Int,
    ): String? {
        val sb = StringBuilder(128)
        while (true) {
            val c = reader.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length >= maxChars) return null
            sb.append(c.toChar())
        }
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val map = HashMap<String, String>()
        raw.split('&').forEach { pair ->
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            if (k.isNotEmpty()) map[urlDecode(k)] = urlDecode(v)
        }
        return map
    }

    private fun urlDecode(value: String): String = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun urlEncode(value: String): String =
        runCatching {
            java.net.URLEncoder
                .encode(value, "UTF-8")
                .replace("+", "%20")
        }.getOrDefault(value)

    private fun escape(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            // 本页属性用单引号包裹，单引号也必须转义，否则 value='...' 仍可被闭合注入
            .replace("'", "&#39;")

    private fun parseDate(raw: String): Long? {
        if (raw.isBlank()) return null
        return runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(raw)?.time }.getOrNull()
    }

    /** 体积格式化：直接复用 [FileUtils.formatFileSize]（#112），不维护第二份实现 */
    private fun formatSize(bytes: Long): String = FileUtils.formatFileSize(bytes)
}
