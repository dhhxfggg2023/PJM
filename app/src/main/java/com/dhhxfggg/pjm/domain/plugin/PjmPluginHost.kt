package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [PjmPluginContext] 的宿主实现：把插件的字符串调用接到 HTTP 桥、私有安全存储与日志。
 *
 * 所有跨边界数据都是 JSON 文本；插件抛出的异常在这里被兜住并转成 `ok=false`，
 * 不让一个插件的缺陷冒成宿主的崩溃。
 *
 * ### 流式接收者按调用隔离
 * 以前只有一个 `streamSink` 字段：同一插件的两次并发流式调用会互相覆盖，先结束的调用还会把
 * 后者的 sink 清掉，增量串到别的回答里。现在每次 [beginStream] 注册一个独立的接收者，
 * [emit] 广播给当前所有接收者，[endStream] 只移除自己注册的那一个。
 */
class PjmPluginHost(
    private val manifest: PjmPluginManifest,
    private val http: PluginHttpBridge,
    private val secureStore: PjmPluginSecureStore,
    /** 宿主可替换的 HTTP 传输（测试注入假实现；生产走真实 OkHttp） */
    private val transport: PluginHostTransport = OkHttpPluginTransport(http),
) : PjmPluginContext {
    private val allowHosts: Set<String> = manifest.allowHosts.mapNotNull { PjmPluginManifest.normalizeHost(it) }.toSet()

    class SinkRegistration internal constructor(
        val sink: (String) -> Unit,
    )

    private val sinks = CopyOnWriteArrayList<SinkRegistration>()

    /** 注册一个流式接收者；返回的句柄交给 [endStream] 移除（只移除自己）。 */
    fun beginStream(sink: (String) -> Unit): SinkRegistration {
        val registration = SinkRegistration(sink)
        sinks.add(registration)
        return registration
    }

    /** 移除 [beginStream] 注册的那个接收者；未注册过的句柄无效果。 */
    fun endStream(registration: SinkRegistration) {
        sinks.remove(registration)
    }

    /** 兼容旧调用：清空全部流式接收者。新代码应使用 [endStream] 按句柄移除。 */
    fun endAllStreams() {
        sinks.clear()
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
        if (sinks.isEmpty()) return "{\"ok\":false}"
        var anyOk = false
        var lastError: String? = null
        // 快照遍历：回调里可能再次触发注册/注销。
        sinks.toList().forEach { registration ->
            try {
                registration.sink(eventJson)
                anyOk = true
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }
        return if (lastError != null && !anyOk) errorJson(lastError) else "{\"ok\":true}"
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
