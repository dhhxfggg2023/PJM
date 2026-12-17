package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * [PjmPluginContext] 的宿主实现：把插件的字符串调用接到 HTTP 桥、私有安全存储与日志。
 *
 * 所有跨边界数据都是 JSON 文本；插件抛出的异常在这里被兜住并转成 `ok=false`，
 * 不让一个插件的缺陷冒成宿主的崩溃。
 */
class PjmPluginHost(
    private val manifest: PjmPluginManifest,
    private val http: PluginHttpBridge,
    private val secureStore: PjmPluginSecureStore,
    /** 宿主可替换的 HTTP 传输（测试注入假实现；生产走真实 OkHttp） */
    private val transport: PluginHostTransport = OkHttpPluginTransport(http),
) : PjmPluginContext {
    private val allowHosts: Set<String> = manifest.allowHosts.mapNotNull { PjmPluginManifest.normalizeHost(it) }.toSet()

    /** 当前正在进行的流式输出接收者；由 [PjmPluginProvider] 在调用期间设置。 */
    @Volatile
    private var streamSink: ((String) -> Unit)? = null

    fun beginStream(sink: (String) -> Unit) {
        streamSink = sink
    }

    fun endStream() {
        streamSink = null
    }

    override fun pluginId(): String = manifest.id

    override fun httpRequest(requestJson: String): String =
        try {
            val request = parseRequest(requestJson)
            val response = transport.request(request, allowHosts)
            buildJsonObject {
                put("status", JsonPrimitive(response.status))
                put("contentType", JsonPrimitive(response.contentType))
                put("body", JsonPrimitive(response.body))
                response.error?.let { put("error", JsonPrimitive(it)) }
            }.toString()
        } catch (e: Exception) {
            errorJson("请求参数非法：${e.message ?: e.javaClass.simpleName}")
        }

    override fun httpStream(
        requestJson: String,
        sink: PjmStreamSink,
    ): String =
        try {
            val request = parseRequest(requestJson)
            val result =
                transport.stream(request, allowHosts) { eventName, data ->
                    val ack =
                        try {
                            sink.onEvent(eventName, data)
                        } catch (e: Exception) {
                            PjmLogger.w(TAG, "插件流式回调抛出异常：${e.message ?: e.javaClass.simpleName}")
                            return@stream false
                        }
                    val obj = runCatching { Json.parseToJsonElement(ack) as? JsonObject }.getOrNull()
                    val ok = (obj?.get("ok") as? JsonPrimitive)?.booleanOrNull ?: false
                    val done = (obj?.get("done") as? JsonPrimitive)?.booleanOrNull ?: false
                    // ok=false 或 done=true 都让宿主停止继续读取。
                    ok && !done
                }
            buildJsonObject {
                put("status", JsonPrimitive(result.status))
                put("contentType", JsonPrimitive(result.contentType))
                result.body?.let { put("body", JsonPrimitive(it)) }
                result.error?.let { put("error", JsonPrimitive(it)) }
                put("aborted", JsonPrimitive(result.abortedBySink))
            }.toString()
        } catch (e: Exception) {
            errorJson("流式请求参数非法：${e.message ?: e.javaClass.simpleName}")
        }

    override fun storeGet(key: String): String? = secureStore.load(manifest.id, key)

    override fun storePut(
        key: String,
        value: String,
    ): Boolean = secureStore.save(manifest.id, key, value)

    override fun storeRemove(key: String) {
        secureStore.remove(manifest.id, key)
    }

    override fun log(
        level: String,
        message: String,
    ) {
        // 插件日志只进宿主日志，不打印到界面；消息内容由插件负责不含凭据。
        val line = "[${manifest.id}] ${message.take(MAX_LOG_CHARS)}"
        when (level.lowercase()) {
            "warn", "warning" -> PjmLogger.w(TAG, line)
            "error" -> PjmLogger.w(TAG, line)
            else -> PjmLogger.i(TAG, line)
        }
    }

    override fun emit(eventJson: String): String {
        val sink = streamSink ?: return "{\"ok\":false}"
        return try {
            sink(eventJson)
            "{\"ok\":true}"
        } catch (e: Exception) {
            errorJson(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun errorJson(message: String): String =
        buildJsonObject {
            put("status", JsonPrimitive(0))
            put("contentType", JsonPrimitive(""))
            put("body", JsonPrimitive(""))
            put("error", JsonPrimitive(message))
        }.toString()

    private fun parseRequest(raw: String): PluginHttpRequest {
        val obj = Json.parseToJsonElement(raw) as? JsonObject ?: error("请求必须是 JSON 对象")
        val url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: error("缺少 url")
        val method = (obj["method"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: "GET"
        val headers =
            (obj["headers"] as? JsonObject)
                ?.mapNotNull { (k, v) ->
                    val value = (v as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                    k to value
                }.orEmpty()
                .toMap()
        val body = (obj["body"] as? JsonPrimitive)?.contentOrNull
        val timeoutMs = (obj["timeoutMs"] as? JsonPrimitive)?.longOrNull ?: PluginHttpRequest.DEFAULT_TIMEOUT_MS
        return PluginHttpRequest(url = url, method = method, headers = headers, body = body, timeoutMs = timeoutMs)
    }

    private companion object {
        const val TAG = "PjmPlugin"
        const val MAX_LOG_CHARS = 500
    }
}
