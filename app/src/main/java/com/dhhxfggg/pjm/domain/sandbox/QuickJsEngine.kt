package com.dhhxfggg.pjm.domain.sandbox

import androidx.annotation.Keep
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * QuickJS 沙箱求值器。
 *
 * ### 铁盒子的地基
 * 脚本在这里只有纯计算能力：JNI 侧用 JS_NewContextRaw 按需装配 intrinsic，
 * 故意不装 Promise/TypedArrays；不链接 quickjs-libc，因此没有文件系统、
 * 进程、标准 IO、网络。eval 与 Function 两个全局被显式删除。
 * 内存/栈/墙钟三重硬限由 native 强制。
 *
 * ### 唯一的出口
 * 只有显式传入 [HostHttpBridge] 时才会装上 http.request。不传就是纯计算沙箱，
 * 脚本里连 http 这个名字都不存在 —— 「有没有网络」是构造期决定的事实，
 * 不是运行期的一个开关。
 */
internal object QuickJsEngine {
    init {
        // 与 CryptoUtils 共用一个 libpjm.so；native 里两组 JNI 入口并存。
        System.loadLibrary("pjm")
    }

    /** 求值结果。value/error 都是脚本返回值的字符串形式（JSON 友好）。 */
    sealed interface Result {
        data class Ok(
            val value: String,
        ) : Result

        data class Failure(
            val kind: Kind,
            val message: String,
        ) : Result

        enum class Kind { ERROR, TIMEOUT, OOM }
    }

    /**
     * 求值一段脚本。
     *
     * @param source JS 源码
     * @param timeoutMs 墙钟上限（1..60000），超时 native 会中断求值
     * @param memoryLimitMb 内存上限（1..128）
     * @param http 传入则装上 http.request；null 表示这个脚本没有任何网络能力
     */
    fun evaluate(
        source: String,
        timeoutMs: Int = 5000,
        memoryLimitMb: Int = SandboxHttpPolicy.RUN_MEMORY_MB,
        http: HostHttpBridge? = null,
        capability: HostCapabilityBridge? = null,
    ): Result {
        val handle =
            if (http != null || capability != null) {
                nativeCreateBridge(http, capability)
            } else {
                0L
            }
        // native 的中断回调只能掐 JS 指令，掐不断宿主 OkHttp 的 connect/read；
        // 同一份墙钟预算必须写进 bridge 实例，JNI 侧两座桥的参数个数保持不变。
        val safeTimeoutMs = timeoutMs.coerceIn(1, 60_000).toLong()
        http?.beginEvaluation(System.nanoTime() + safeTimeoutMs * 1_000_000L)
        capability?.beginEvaluation(System.nanoTime() + safeTimeoutMs * 1_000_000L)
        try {
            val raw = nativeEvaluate(source, timeoutMs, memoryLimitMb, handle)
            return parseResult(raw)
        } finally {
            http?.endEvaluation()
            capability?.endEvaluation()
            if (handle != 0L) nativeDestroyBridge(handle)
        }
    }

    private fun parseResult(raw: String): Result {
        val root =
            runCatching { Json.parseToJsonElement(raw).jsonObject }
                .getOrElse { return Result.Failure(Result.Kind.ERROR, "无法解析求值结果") }
        val ok = root["ok"]?.jsonPrimitive?.content == "true"
        if (ok) {
            return Result.Ok(root["value"]?.jsonPrimitive?.content.orEmpty())
        }
        val kind =
            when (root["kind"]?.jsonPrimitive?.content) {
                "timeout" -> Result.Kind.TIMEOUT
                "oom" -> Result.Kind.OOM
                else -> Result.Kind.ERROR
            }
        return Result.Failure(kind, root["error"]?.jsonPrimitive?.content.orEmpty())
    }

    @JvmStatic
    private external fun nativeEvaluate(
        source: String,
        timeoutMs: Int,
        memoryLimitMb: Int,
        bridgeHandle: Long,
    ): String

    @JvmStatic
    private external fun nativeCreateBridge(
        http: HostHttpBridge?,
        capability: HostCapabilityBridge?,
    ): Long

    @JvmStatic
    private external fun nativeDestroyBridge(handle: Long)
}

/**
 * 脚本的 HTTP 出口在 Kotlin 侧的实现。
 *
 * native 通过 JNI 调 [request]，这里再走 [SandboxHttpFetcher]。
 * **所有安全判定都在 [SandboxHttpFetcher] / [SandboxHttpPolicy] 里**，
 * 它们都是纯 Kotlin，能用 JVM 单测穷举，不需要设备。
 *
 * 方法名与签名被 native 的 GetMethodID 硬编码，改名必须同步改 C++。
 * 墙钟截止时间放在实例字段里（而不是加第五个 JNI 参数），这样
 * GetMethodID 看到的 `(String,String,String,String)String` 契约保持不变。
 */
@Keep
internal open class HostHttpBridge(
    private val fetcher: HttpFetcher,
    /** 仅测试/干跑使用：每次请求完成后回调（url, method, headersJson, body, responseJson），不参与反射契约。 */
    private val onExchange: ((String, String, String, String?, String) -> Unit)? = null,
) {
    // 0 = 没有求值在进行；native 只在同步 http.request 期间读取它。
    @Volatile
    private var deadlineNanos: Long = 0L

    internal fun beginEvaluation(deadlineNanos: Long) {
        this.deadlineNanos = deadlineNanos
    }

    internal fun endEvaluation() {
        deadlineNanos = 0L
    }

    /**
     * 由 native 在脚本线程上同步调用。
     *
     * 用 runBlocking 是刻意的：QuickJS 的求值是单线程的，脚本在 http.request
     * 返回前本来就做不了别的事。异步返回需要 Promise 支持，而第一阶段
     * 故意没装 Promise intrinsic。
     */
    @Keep
    @Suppress("unused") // 由 native 反射式调用
    fun request(
        url: String,
        method: String,
        headersJson: String,
        body: String?,
    ): String =
        runBlocking {
            val remainingMs =
                if (deadlineNanos == 0L) {
                    Long.MAX_VALUE
                } else {
                    ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
                }
            val headers =
                runCatching {
                    Json
                        .parseToJsonElement(headersJson)
                        .jsonObject
                        .mapValues { (_, v) -> v.jsonPrimitive.content }
                }.getOrElse {
                    // 请求头解析失败必须拒绝本次请求，绝不能静默丢掉 headers（包括凭据头）后照发。
                    return@runBlocking buildJsonObject {
                        put("ok", false)
                        put("error", "请求头格式错误：headers 必须是字符串到字符串的 JSON 对象（" + it.javaClass.simpleName + "）")
                    }.toString()
                }

            val outcome =
                withTimeoutOrNull(remainingMs) {
                    fetcher.fetchWithBudget(url, method, headers, body, remainingMs)
                } ?: SandboxHttpFetcher.Outcome.Failed("网络请求超时")

            when (outcome) {
                is SandboxHttpFetcher.Outcome.Ok ->
                    buildJsonObject {
                        put("ok", true)
                        put("status", outcome.status)
                        put("url", outcome.finalUrl)
                        put("body", outcome.body)
                    }.toString()
                is SandboxHttpFetcher.Outcome.Failed ->
                    buildJsonObject {
                        put("ok", false)
                        put("error", outcome.reason)
                    }.toString()
            }.also { responseJson -> onExchange?.invoke(url, method, headersJson, body, responseJson) }
        }
}
