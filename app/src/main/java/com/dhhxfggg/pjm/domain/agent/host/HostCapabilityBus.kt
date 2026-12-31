package com.dhhxfggg.pjm.domain.agent.host

import com.dhhxfggg.pjm.domain.ai.OutboundLeakDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 宿主能力总线向对话/界面输出的回调（`pjm.ui.*`）。 */
internal interface HostEmitter {
    fun emitFile(path: String)

    fun progress(
        done: Long,
        total: Long,
        message: String,
    )

    companion object {
        val NOOP =
            object : HostEmitter {
                override fun emitFile(path: String) = Unit

                override fun progress(
                    done: Long,
                    total: Long,
                    message: String,
                ) = Unit
            }
    }
}

/**
 * 宿主能力总线：`pjm.__call(method, argsJson)` 的唯一 Kotlin 实现。
 *
 * 路由、权限校验、参数解析、句柄/额度控制、出站防泄露全部在这里；native 只转发。
 * 所有方法默认关闭：方法未登记、或 manifest 未声明所需权限，一律拒绝。
 *
 * @param pluginId 插件标识，用于工作区与 KV 命名空间
 * @param permissions manifest 声明的权限集合
 * @param platform 平台适配器；纯 JVM 单测用内存实现
 */
internal class HostCapabilityBus(
    private val pluginId: String,
    permissions: Collection<String>,
    private val platform: HostPlatform,
    private val allowHosts: Set<String> = emptySet(),
    private val taint: TaintSet = TaintSet(),
    private val emit: HostEmitter = HostEmitter.NOOP,
    private val dryRun: Boolean = false,
    private val handles: HandleTable = HandleTable(),
    private val netFetch: HostNetFetch? = null,
) {
    private val permissions: Set<String> = permissions.toSet()
    private val actions: MutableList<String> = mutableListOf()

    val dryRunActions: List<String> get() = actions.toList()

    /** 供 native 单点入口调用：永远返回 JSON 字符串，不向 JNI 抛异常（取消除外）。 */
    fun dispatch(
        method: String,
        argsJson: String,
        timeoutMs: Long = Long.MAX_VALUE,
    ): String =
        try {
            val args = parseArgs(argsJson)
            val result =
                runBlocking {
                    if (timeoutMs <= 0L) {
                        null
                    } else {
                        withTimeoutOrNull(timeoutMs) { route(method.trim(), args) }
                    }
                } ?: throw HostCallException("宿主能力调用超时")
            buildJsonObject {
                put("ok", true)
                put("result", result)
            }.toString()
        } catch (e: HostCallException) {
            failure(e.message ?: "调用被拒绝")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure("调用失败：" + (e.message ?: e.javaClass.simpleName))
        }

    fun release() {
        handles.releaseAll()
        actions.clear()
        taint.clear()
    }

    private fun failure(reason: String): String =
        buildJsonObject {
            put("ok", false)
            put("error", reason)
        }.toString()

    private fun parseArgs(argsJson: String): JsonObject {
        val trimmed = argsJson.trim()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return JsonObject(emptyMap())
        val element =
            runCatching { Json.parseToJsonElement(trimmed) }.getOrElse { throw HostCallException("参数不是合法 JSON") }
        return when (element) {
            is JsonObject -> element
            is JsonPrimitive -> if (element is JsonNull) JsonObject(emptyMap()) else JsonObject(mapOf("text" to element))
            is JsonArray -> throw HostCallException("参数必须是 JSON 对象")
        }
    }

    private suspend fun route(
        method: String,
        args: JsonObject,
    ): JsonElement {
        val required = HostMethods.permissionOf(method) ?: throw HostCallException("未知的宿主能力：" + method.take(64))
        if (!permissions.containsAll(required)) {
            val missing = (required - permissions).sorted().joinToString("、")
            throw HostCallException("权限不足：调用 " + method + " 需要声明 " + missing + "（当前 manifest 未声明）")
        }
        return when (method) {
            HostMethods.UTILS_URL_RESOLVE -> JsonPrimitive(HostTextTools.urlResolve(args))
            HostMethods.UTILS_BASE64_ENCODE -> JsonPrimitive(HostTextTools.base64Encode(args))
            HostMethods.UTILS_BASE64_DECODE -> JsonPrimitive(HostTextTools.base64Decode(args))
            HostMethods.UTILS_HASH -> JsonPrimitive(HostTextTools.hash(args))
            HostMethods.HTML_TEXT -> JsonPrimitive(HostTextTools.htmlText(args))
            HostMethods.HTML_SELECT -> Json.parseToJsonElement(HostTextTools.htmlSelect(args))
            HostMethods.HTML_SELECT_BY_REF -> selectByRef(args)
            HostMethods.KV_GET, HostMethods.KV_SET, HostMethods.KV_REMOVE -> kv(method, args)
            else -> ops().dispatch(method, args)
        }
    }

    private fun ops(): HostCapabilityOps =
        HostCapabilityOps(
            bus = this,
            platform = platform,
            dryRun = dryRun,
            handles = handles,
            taint = taint,
            emit = emit,
            allowHosts = allowHosts,
            netFetch = netFetch,
            pluginId = pluginId,
        )

    private fun selectByRef(args: JsonObject): JsonElement {
        val id = args.stringArg("handleId") ?: throw HostCallException("缺少 handleId")
        val selector = args.stringArg("selector") ?: throw HostCallException("缺少 selector")
        val html = handles.text(id) ?: throw HostCallException("句柄不存在或已释放：" + id.take(24))
        return Json.parseToJsonElement(HostTextTools.select(html, selector))
    }

    private fun kv(
        method: String,
        args: JsonObject,
    ): JsonElement {
        val key = args.stringArg("key")?.trim().orEmpty()
        if (!KV_KEY.matches(key)) throw HostCallException("KV 键不合法（仅允许字母数字 . _ : -，最长 128）")
        val store = platform.kvFor(pluginId)
        return when (method) {
            HostMethods.KV_GET -> store.get(key)?.let { JsonPrimitive(it) } ?: JsonNull
            HostMethods.KV_SET -> {
                val value = args.stringArg("value") ?: throw HostCallException("缺少 value")
                if (dryRun) return dryRunResult("wouldKvSet")
                if (value.toByteArray(Charsets.UTF_8).size > HostKvStore.MAX_VALUE_BYTES) throw HostCallException("KV 值超过单键上限")
                if (!store.set(key, value)) throw HostCallException("KV 写入失败或总容量超过 1MB")
                JsonPrimitive(true)
            }
            else -> {
                if (dryRun) return dryRunResult("wouldKvRemove")
                store.remove(key)
                JsonPrimitive(true)
            }
        }
    }

    internal fun recordAction(action: String) {
        if (actions.size < MAX_ACTIONS) actions.add(action)
    }

    internal fun dryRunResult(would: String): JsonObject {
        recordAction(would)
        return buildJsonObject {
            put("dryRun", true)
            put("would", would)
        }
    }

    internal fun checkOutbound(outbound: String) {
        if (taint.leaks(outbound)) throw HostCallException(OutboundLeakDetector.BLOCKED_REASON)
    }

    companion object {
        private const val MAX_ACTIONS = 64
        private val KV_KEY = Regex("^[A-Za-z0-9._:-]{1,128}$")
    }
}
