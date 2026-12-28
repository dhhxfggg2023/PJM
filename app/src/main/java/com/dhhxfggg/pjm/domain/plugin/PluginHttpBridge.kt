package com.dhhxfggg.pjm.domain.plugin

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 插件发起的 HTTP 请求（宿主侧表示）。 */
data class PluginHttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}

/** 非流式请求的结果；[error] 非空表示传输层失败（没有拿到响应）。 */
data class PluginHttpResponse(
    val status: Int,
    val contentType: String,
    val body: String,
    val error: String? = null,
)

/**
 * 流式请求的结果。
 *
 * @property status 响应状态码；0 表示传输失败（未拿到响应头）
 * @property contentType 响应 Content-Type 原文
 * @property body 仅当响应不是 `text/event-stream` 时给出（便于插件解析 JSON 错误体）
 * @property error 传输失败或流中途断开的原因
 * @property abortedBySink 是否由插件回调主动要求停止（不是错误）
 */
data class PluginStreamResult(
    val status: Int,
    val contentType: String,
    val body: String? = null,
    val error: String? = null,
    val abortedBySink: Boolean = false,
)

/**
 * 插件 HTTP 出口：约束主动经宿主 HTTP 桥代发的请求逐跳白名单与协议安全。
 *
 * 原生 DEX 插件代码本身拥有应用进程权限，安装时应审慎确认权限声明。
 *
 * ### 安全边界
 * - 主机必须命中插件 manifest 的 `allowHosts`（精确匹配，小写化后比较）；
 * - 只允许 HTTPS；仅回环地址（127.0.0.1 / localhost / ::1）允许明文，供本机服务与测试；
 * - 重定向由宿主手动跟随，每一跳重新校验主机与协议；跨源跳转剥离凭据请求头；
 * - 不转发宿主自己的任何 Cookie / 凭据；插件只能带自己请求头里的东西；
 * - 响应体有上限（防压缩炸弹 / 拖垮内存）。
 *
 * @param allowLoopbackHttp 仅作用于 allowHosts 命中的回环地址（127.0.0.1 / localhost / ::1），
 * 允许这些回环地址使用明文 HTTP；不放宽远端主机的明文 HTTP。
 */
class PluginHttpBridge(
    client: OkHttpClient = defaultClient(),
    private val allowLoopbackHttp: Boolean = true,
) {
    private val client: OkHttpClient =
        client
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

    /** 非流式请求：读完整响应体（有上限）。 */
    fun execute(
        request: PluginHttpRequest,
        allowHosts: Set<String>,
    ): PluginHttpResponse {
        var current = request.url.trim()
        var currentRequest = request
        var redirects = 0
        while (true) {
            val verdict = authorize(current, allowHosts)
            if (verdict != null) return PluginHttpResponse(status = 0, contentType = "", body = "", error = verdict)
            val built =
                buildRequest(current, currentRequest, acceptSse = false)
                    ?: return PluginHttpResponse(status = 0, contentType = "", body = "", error = "请求无法构造（地址或请求头非法）")
            val call = client.newCall(built)
            call.timeout().timeout(currentRequest.timeoutMs.coerceIn(1_000L, MAX_TIMEOUT_MS), TimeUnit.MILLISECONDS)
            try {
                call.execute().use { response ->
                    if (response.code in REDIRECT_CODES) {
                        if (++redirects > MAX_REDIRECTS) {
                            return PluginHttpResponse(status = 0, contentType = "", body = "", error = "重定向次数过多")
                        }
                        val location = response.header("Location") ?: return PluginHttpResponse(status = 0, contentType = "", body = "", error = "重定向缺少 Location")
                        val next =
                            migrateForRedirect(response.request.url, location, response.code, currentRequest)
                                ?: return PluginHttpResponse(status = 0, contentType = "", body = "", error = "重定向目标无法解析")
                        current = next.url
                        currentRequest = next.request
                        continue
                    }
                    val bytes =
                        readCapped(response.body, MAX_RESPONSE_BYTES)
                            ?: return PluginHttpResponse(status = response.code, contentType = response.header("Content-Type").orEmpty(), body = "", error = "响应超过体积上限")
                    return PluginHttpResponse(
                        status = response.code,
                        contentType = response.header("Content-Type").orEmpty(),
                        body = bytes.toString(Charsets.UTF_8),
                    )
                }
            } catch (e: IOException) {
                return PluginHttpResponse(status = 0, contentType = "", body = "", error = "网络错误：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /**
     * 流式请求（SSE）。
     *
     * 仅当响应是 `text/event-stream` 时逐事件回调 [onEvent]；
     * 非 SSE 响应读完整响应体（有上限）放进 [PluginStreamResult.body] 交回插件。
     * [onEvent] 返回 false 表示插件已得到最终结果，宿主停止读取。
     */
    fun executeStream(
        request: PluginHttpRequest,
        allowHosts: Set<String>,
        onEvent: (eventName: String, data: String) -> Boolean,
    ): PluginStreamResult {
        var current = request.url.trim()
        var currentRequest = request
        var redirects = 0
        while (true) {
            val verdict = authorize(current, allowHosts)
            if (verdict != null) return PluginStreamResult(status = 0, contentType = "", error = verdict)
            val built =
                buildRequest(current, currentRequest, acceptSse = true)
                    ?: return PluginStreamResult(status = 0, contentType = "", error = "请求无法构造（地址或请求头非法）")
            val call = client.newCall(built)
            call.timeout().timeout(currentRequest.timeoutMs.coerceIn(1_000L, MAX_TIMEOUT_MS), TimeUnit.MILLISECONDS)
            try {
                val response = call.execute()
                if (response.code in REDIRECT_CODES) {
                    response.close()
                    if (++redirects > MAX_REDIRECTS) {
                        return PluginStreamResult(status = 0, contentType = "", error = "重定向次数过多")
                    }
                    val location = response.header("Location") ?: return PluginStreamResult(status = 0, contentType = "", error = "重定向缺少 Location")
                    val next =
                        migrateForRedirect(response.request.url, location, response.code, currentRequest)
                            ?: return PluginStreamResult(status = 0, contentType = "", error = "重定向目标无法解析")
                    current = next.url
                    currentRequest = next.request
                    continue
                }
                response.use { resp ->
                    val contentType = resp.header("Content-Type").orEmpty()
                    if (!isEventStream(contentType)) {
                        val bytes = readCapped(resp.body, MAX_RESPONSE_BYTES)
                        return PluginStreamResult(
                            status = resp.code,
                            contentType = contentType,
                            body = bytes?.toString(Charsets.UTF_8).orEmpty(),
                        )
                    }
                    if (!resp.isSuccessful) {
                        val bytes = readCapped(resp.body, MAX_RESPONSE_BYTES)
                        return PluginStreamResult(status = resp.code, contentType = contentType, body = bytes?.toString(Charsets.UTF_8).orEmpty())
                    }
                    val source = resp.body?.source() ?: return PluginStreamResult(status = resp.code, contentType = contentType, error = "响应缺少 body")
                    return pumpSse(source, resp.code, contentType, onEvent)
                }
            } catch (e: IOException) {
                return PluginStreamResult(status = 0, contentType = "", error = "网络错误：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private data class RedirectHop(
        val url: String,
        val request: PluginHttpRequest,
    )

    /** 计算下一跳地址与请求：方法按 301/302/303/307/308 迁移，跨源时剥离凭据头（不区分大小写）。 */
    private fun migrateForRedirect(
        previousUrl: HttpUrl,
        location: String,
        statusCode: Int,
        request: PluginHttpRequest,
    ): RedirectHop? {
        val nextUrl = previousUrl.resolve(location) ?: return null
        val method = request.method.trim().uppercase()
        val migrated =
            when {
                (statusCode == 301 || statusCode == 302) && method == "POST" -> request.copy(method = "GET", body = null)
                statusCode == 303 && method != "GET" && method != "HEAD" -> request.copy(method = "GET", body = null)
                else -> request
            }
        val nextRequest =
            if (originOf(previousUrl) != originOf(nextUrl)) {
                migrated.copy(headers = migrated.headers.filterKeys { it.lowercase() !in CREDENTIAL_HEADERS })
            } else {
                migrated
            }
        return RedirectHop(url = nextUrl.toString(), request = nextRequest)
    }

    private fun originOf(url: HttpUrl): String = "${url.scheme}://${url.host.lowercase()}:${url.port}"

    private fun pumpSse(
        source: BufferedSource,
        status: Int,
        contentType: String,
        onEvent: (String, String) -> Boolean,
    ): PluginStreamResult {
        var eventName = ""
        val dataLines = mutableListOf<String>()
        var totalBytes = 0L

        fun dispatch(): Boolean {
            if (dataLines.isEmpty()) {
                eventName = ""
                return true
            }
            val payload = dataLines.joinToString("\n")
            dataLines.clear()
            val name = eventName
            eventName = ""
            return onEvent(name, payload)
        }
        try {
            while (true) {
                val raw = source.readUtf8Line() ?: break
                totalBytes += raw.length + 1
                if (totalBytes > MAX_STREAM_BYTES) {
                    return PluginStreamResult(status = status, contentType = contentType, error = "流式响应超过体积上限")
                }
                when {
                    raw.isEmpty() -> if (!dispatch()) return PluginStreamResult(status, contentType, abortedBySink = true)
                    raw.startsWith(":") -> Unit
                    raw.startsWith("event:") -> eventName = raw.removePrefix("event:").trim()
                    raw.startsWith("data:") -> {
                        var value = raw.removePrefix("data:")
                        if (value.startsWith(" ")) value = value.substring(1)
                        dataLines += value
                    }
                    else -> Unit
                }
            }
            // 流结束时最后一条事件可能没有尾随空行：补一次派发，避免丢掉 message_delta。
            if (!dispatch()) return PluginStreamResult(status, contentType, abortedBySink = true)
            return PluginStreamResult(status = status, contentType = contentType)
        } catch (e: IOException) {
            return PluginStreamResult(status = status, contentType = contentType, error = "流中断：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 返回 null 表示允许；否则返回拒绝原因。 */
    private fun authorize(
        url: String,
        allowHosts: Set<String>,
    ): String? {
        val parsed = url.toHttpUrlOrNull() ?: return "地址非法"
        val host = parsed.host.lowercase()
        if (host !in allowHosts) return "主机不在插件白名单内：$host"
        val loopback = host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
        if (parsed.scheme != "https" && !(parsed.scheme == "http" && allowLoopbackHttp && loopback)) {
            return "只允许 HTTPS 请求（明文仅限本机回环）"
        }
        return null
    }

    private fun buildRequest(
        url: String,
        request: PluginHttpRequest,
        acceptSse: Boolean,
    ): Request? {
        val method = request.method.trim().uppercase()
        if (method !in ALLOWED_METHODS) return null
        val builder = Request.Builder().url(url)
        request.headers.forEach { (name, value) ->
            if (!isSafeHeaderName(name) || value.any { it == '\r' || it == '\n' } || name.lowercase() in FORBIDDEN_HEADERS) {
                return null
            }
            builder.header(name, value)
        }
        if (acceptSse) builder.header("Accept", "text/event-stream")
        val body = request.body
        if (body != null && method != "GET" && method != "HEAD") {
            val type =
                request.headers.entries
                    .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                    ?.value
                    ?.toMediaTypeOrNull()
            builder.method(method, body.toRequestBody(type))
        } else {
            builder.method(method, null)
        }
        return builder.build()
    }

    private fun isSafeHeaderName(name: String): Boolean = HEADER_NAME.matches(name)

    private fun readCapped(
        body: okhttp3.ResponseBody?,
        limit: Long,
    ): ByteArray? {
        if (body == null) return ByteArray(0)
        val input = body.byteStream()
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                total += read
                if (total > limit) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    companion object {
        private const val TAG = "PluginHttpBridge"
        const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024
        const val MAX_STREAM_BYTES = 16L * 1024 * 1024
        const val MAX_REDIRECTS = 5
        private const val MAX_TIMEOUT_MS = 180_000L
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "DELETE", "HEAD")
        private val HEADER_NAME = Regex("^[A-Za-z0-9-]{1,64}$")
        private val FORBIDDEN_HEADERS = setOf("host", "content-length", "connection", "transfer-encoding", "proxy-authorization", "cookie")
        private val CREDENTIAL_HEADERS = setOf("authorization", "x-api-key", "proxy-authorization", "x-auth-token")

        fun isEventStream(contentType: String): Boolean {
            val type = contentType.toMediaTypeOrNull() ?: return false
            return type.type.equals("text", ignoreCase = true) && type.subtype.equals("event-stream", ignoreCase = true)
        }

        fun defaultClient(): OkHttpClient =
            OkHttpClient
                .Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
    }
}
