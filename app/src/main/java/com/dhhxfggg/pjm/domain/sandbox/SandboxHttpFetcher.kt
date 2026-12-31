package com.dhhxfggg.pjm.domain.sandbox

import com.dhhxfggg.pjm.domain.ai.search.PublicOnlyDns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [HostHttpBridge] 依赖的抓取能力。
 * 生产只有一个实现；测试用挂起更久的假实现证明墙钟预算确实穿过了 JNI 边界。
 */
internal interface HttpFetcher {
    suspend fun fetchWithBudget(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Long,
    ): SandboxHttpFetcher.Outcome
}

/**
 * 沙箱脚本的 HTTP 出口：宿主代发请求，脚本拿不到 socket。
 *
 * ### 逐跳校验
 * 强制 followRedirects(false)，每一跳都重新过 [SandboxHttpPolicy.authorize]。
 * 交给 OkHttp 自动跳转的话，公网地址 302 到 127.0.0.1 就绕过了白名单。
 *
 * ### 响应体上限
 * 边读边计数，超过上限立刻断开 —— 先读完再判断在压缩炸弹面前没有意义。
 *
 * ### 墙钟预算
 * 外层 [withTimeoutOrNull] 掐整个请求（含全部重定向跳），超时返回 Failed，
 * 绝不把 CancellationException 抛回 JNI。阻塞的 OkHttp execute() 收到协程取消
 * 后必须显式 cancel()，连接/read 才会真的停下来。
 *
 * ### 凭据注入
 * 脚本在请求头里写 [CREDENTIAL_PLACEHOLDER] 占位符，宿主在这里替换成该主机
 * 已保存的真实凭据。**明文只在这一行里出现**：不进脚本、不进日志、不进返回值。
 * 主机没有配凭据时不替换也不报错 —— 脚本会收到 401，由它自己决定怎么处理。
 */
internal class SandboxHttpFetcher(
    private val policy: SandboxHttpPolicy,
    client: OkHttpClient = defaultClient(),
    /** null 表示这个抓取器没有任何凭据能力（纯公开接口场景） */
    private val credentials: CredentialSource? = null,
    /**
     * 允许注入凭据的主机白名单。空集合 = 不注入任何凭据。
     *
     * 与 [policy] 的主机白名单是两件事：能访问某个主机，不等于该主机配了凭据；
     * 插件在 manifest 里声明 credentialHosts，才允许取用那些主机的凭据。
     * 缺了这层，一个只需读公开接口的插件就能顺手拿走同域下的登录态。
     */
    private val credentialScope: Set<String> = emptySet(),
    /**
     * 凭据传输的协议与端口闸门。生产默认只允许 HTTPS 443 端口：凭据占位符只能走标准端口的加密连接，
     * 且重定向到明文 HTTP 必须在发出下一跳之前拒绝。测试用注入点与 [SandboxHttpPolicy] 的
     * guard 同属一种模式（MockWebServer 只能监听本地明文回环）。
     */
    private val credentialTransportGuard: (HttpUrl) -> Boolean = { it.isHttps && it.port == 443 },
    /**
     * 仅测试可见的传输层改写：生产为空，按策略解析出的真实 URL 发请求。
     * 用于在只能监听本地明文回环的 MockWebServer 上验证 HTTPS 凭据与重定向守卫。
     */
    private val transportOverrideForTest: ((HttpUrl) -> HttpUrl)? = null,
) : HttpFetcher {
    // 跳转由 fetch 手动跟，见类注释
    private val client: OkHttpClient = client.newBuilder().followRedirects(followRedirects = false).build()

    /** 一次请求的结果；脚本侧看到的是 JSON */
    sealed interface Outcome {
        data class Ok(
            val status: Int,
            val body: String,
            val finalUrl: String,
            /** 响应原始字节（与 body 同一份，M4 `http.requestToHandle`/`importUrl` 需要按字节入库）。 */
            val bytes: ByteArray = body.toByteArray(Charsets.UTF_8),
            val contentType: String? = null,
        ) : Outcome

        data class Failed(
            val reason: String,
        ) : Outcome
    }

    suspend fun fetch(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        /** 墙钟预算（毫秒）；不传表示沿用 OkHttp 自己的连接/读取超时。 */
        timeoutMs: Long = Long.MAX_VALUE,
    ): Outcome = fetchWithBudget(url, method, headers, body, timeoutMs)

    override suspend fun fetchWithBudget(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Long,
    ): Outcome =
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.IO) {
                var current = url
                var redirects = 0
                var initialOrigin: String? = null
                while (true) {
                    val verdict = policy.authorize(current)
                    if (verdict is SandboxHttpPolicy.Verdict.Rejected) return@withContext Outcome.Failed(verdict.reason)
                    val target = (verdict as SandboxHttpPolicy.Verdict.Allowed).url
                    val targetOrigin = originOf(target)
                    val startOrigin = initialOrigin ?: targetOrigin.also { initialOrigin = it }
                    val wantsCredential = headers.values.any { it == CREDENTIAL_PLACEHOLDER }
                    if (wantsCredential && target.host.lowercase() in credentialScope && !credentialTransportGuard(target)) {
                        return@withContext Outcome.Failed("凭据只能通过 HTTPS 443 端口发送，已拒绝非 443 端口、明文请求或协议降级重定向")
                    }
                    if (wantsCredential && targetOrigin != startOrigin) {
                        return@withContext Outcome.Failed("凭据请求不允许跨源重定向携带凭据（即使重定向目标仍在白名单内）")
                    }

                    val request =
                        runCatching {
                            val wireUrl = transportOverrideForTest?.invoke(target) ?: target
                            Request
                                .Builder()
                                .url(wireUrl)
                                .method(
                                    method.uppercase(),
                                    if (body == null) {
                                        null
                                    } else {
                                        body.toRequestBody(JSON_MEDIA_TYPE)
                                    },
                                ).also { builder ->
                                    headers.forEach { (k, v) ->
                                        builder.header(k, injectCredential(v, target.host))
                                    }
                                }.build()
                        }.getOrElse { return@withContext Outcome.Failed("请求构造失败：" + it.message) }

                    val response =
                        try {
                            executeCancellable(client.newCall(request))
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (failure: Exception) {
                            return@withContext Outcome.Failed("网络错误：" + (failure.message ?: failure.javaClass.simpleName))
                        }

                    response.use { resp ->
                        if (resp.code in REDIRECT_CODES) {
                            if (++redirects > policy.redirectLimit) return@withContext Outcome.Failed("重定向次数过多")
                            val location = resp.header("Location") ?: return@withContext Outcome.Failed("重定向缺少 Location")
                            current = target.resolve(location)?.toString() ?: return@withContext Outcome.Failed("重定向目标无法解析")
                            return@use
                        }
                        val bytes =
                            runCatching { readCapped(resp.body?.byteStream(), policy.responseLimit) }
                                .getOrElse { return@withContext Outcome.Failed("读取响应失败：" + it.message) }
                        if (bytes == null) return@withContext Outcome.Failed("响应超过体积上限")
                        if (!policy.recordBytes(bytes.size.toLong())) return@withContext Outcome.Failed("累计流量超过上限")
                        return@withContext Outcome.Ok(
                            status = resp.code,
                            body = bytes.toString(Charsets.UTF_8),
                            finalUrl = current,
                            bytes = bytes,
                            contentType = resp.header("Content-Type"),
                        )
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                Outcome.Failed("未知错误")
            }
        } ?: Outcome.Failed("网络请求超时")

    /**
     * OkHttp 用异步 enqueue 执行，协程取消时立刻 call.cancel()。
     * 若用阻塞的 execute()，超时后协程栈已经取消，但 OkHttp 仍会等到默认的
     * 30s read timeout 才返回 —— 墙钟预算必须能立刻掐断 socket。
     */
    private suspend fun executeCancellable(call: Call): Response =
        suspendCancellableCoroutine { continuation ->
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        if (continuation.isActive) {
                            continuation.resume(response)
                        } else {
                            response.close()
                        }
                    }
                },
            )
            continuation.invokeOnCancellation { call.cancel() }
        }

    /**
     * 把占位符换成真实凭据。
     *
     * 只认完全等于占位符的头部值，不做子串替换 ——
     * 子串替换会让脚本用拼接的方式把凭据嵌进 URL 或响应体带出去。
     */
    private fun injectCredential(
        value: String,
        host: String,
    ): String {
        if (value != CREDENTIAL_PLACEHOLDER) return value
        if (host.lowercase() !in credentialScope) return value
        return credentials?.reveal(host) ?: value
    }

    private fun originOf(url: HttpUrl): String = "${url.scheme}://${url.host.lowercase()}:${url.port}"

    /** 限长读取；超限返回 null */
    private fun readCapped(
        input: java.io.InputStream?,
        limit: Long,
    ): ByteArray? {
        if (input == null) return ByteArray(0)
        val buffer = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        var total = 0L
        input.use { stream ->
            while (true) {
                val read = stream.read(chunk)
                if (read <= 0) break
                total += read
                if (total > limit) return null
                buffer.write(chunk, 0, read)
            }
        }
        return buffer.toByteArray()
    }

    companion object {
        private const val TAG = "SandboxHttpFetcher"

        /**
         * 脚本写这个值表示「用这个主机已保存的凭据」。
         *
         * 取值刻意不像任何真实凭据格式：万一某处把请求头打进了日志，
         * 看到的是一个明显的占位符，而不是疑似泄漏的密文。
         */
        const val CREDENTIAL_PLACEHOLDER = "<pjm-credential>"

        private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient =
            OkHttpClient
                .Builder()
                // 生产默认只解析公网地址：封堵 DNS rebinding / 别名指向 127.0.0.1、内网。
                .dns(PublicOnlyDns())
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
    }
}
