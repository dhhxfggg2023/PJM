package com.dhhxfggg.pjm.domain.transfer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * 手机端传输服务（8787）的 HMAC 双向认证守卫：校验客户端证明、阻止重放并生成本次响应的服务端回证。
 *
 * - nonce 必须是一次性的 32 位小写 hex；同一 nonce 在时间窗内再次出现一律拒绝；
 * - 时间戳允许 ±[TransferHmac.MAX_CLOCK_SKEW_MS] 的时钟偏差；
 * - 响应回证按线程暂存（每个连接在同一个 worker 线程处理），写入响应头后立即清除。
 */
internal class TransferAuthGuard(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val usedNonces = LinkedHashMap<String, Long>()
    private val responseProof = ThreadLocal<String?>()

    /** 校验通过并登记 nonce 时返回 true，同时把服务端回证绑定到当前线程的响应 */
    fun verifyAndRecord(
        token: String,
        method: String,
        pathAndQuery: String,
        headers: Map<String, String>,
    ): Boolean {
        responseProof.remove()
        // 兼容已发布的 v2.3.6 正式版 App / 旧版电脑工具：它们只发 X-PJM-Token 头。
        // 只要出现 x-pjm-auth 就必须按严格 HMAC 校验（防止降级绕过）；没有 x-pjm-auth 才走令牌头匹配。
        // URL 查询参数 ?token= 永远不在这里读取，继续拒绝。
        if (!headers.containsKey(TransferHmac.HEADER_AUTH)) {
            val legacy = headers[HEADER_LEGACY_TOKEN]?.trim()
            if (legacy.isNullOrEmpty() || !TransferHmac.constantTimeEquals(legacy, token)) return false
            return true
        }
        val nonce = headers[TransferHmac.HEADER_NONCE] ?: return false
        val ts = headers[TransferHmac.HEADER_TIMESTAMP] ?: return false
        val auth = headers[TransferHmac.HEADER_AUTH] ?: return false
        if (!TransferHmac.isHex(nonce, 32) || !TransferHmac.isHex(auth, 64)) return false
        val tsNum = ts.toLongOrNull() ?: return false
        val now = clock()
        if (kotlin.math.abs(now - tsNum) > TransferHmac.MAX_CLOCK_SKEW_MS) return false
        val expected = TransferHmac.clientProof(token, method, pathAndQuery, ts, nonce)
        if (!TransferHmac.constantTimeEquals(expected, auth)) return false
        synchronized(lock) {
            usedNonces.entries.removeAll { it.value <= now }
            if (usedNonces.containsKey(nonce)) return false
            usedNonces[nonce] = tsNum + TransferHmac.MAX_CLOCK_SKEW_MS + 1
            while (usedNonces.size > MAX_TRACKED_NONCES) {
                val eldest = usedNonces.entries.iterator()
                eldest.next()
                eldest.remove()
            }
        }
        responseProof.set(TransferHmac.serverProof(token, method, pathAndQuery, ts, nonce))
        return true
    }

    /** 本次请求的响应头行；未认证请求返回空串 */
    fun responseHeaderLine(): String = responseProof.get()?.let { "${TransferHmac.HEADER_SERVER_AUTH}: $it\r\n" } ?: ""

    fun clearResponseProof() {
        responseProof.remove()
    }

    companion object {
        const val HEADER_LEGACY_TOKEN = "x-pjm-token"
        private const val MAX_TRACKED_NONCES = 8192
    }
}

/** 客户端：为一次请求生成 HMAC 头并在收到响应后校验服务端回证。tokenProvider 返回 null/空 表示未启用鉴权（旧行为/单测）。 */
internal class TransferAuthClient(
    private val tokenProvider: () -> String?,
) {
    inner class Signed(
        val nonce: String,
        val timestamp: String,
        val method: String,
        val pathAndQuery: String,
    ) {
        private val mac = TransferHmac.clientProof(tokenProvider() ?: "", method, pathAndQuery, timestamp, nonce)

        fun applyTo(conn: java.net.HttpURLConnection) {
            conn.setRequestProperty(TransferHmac.HEADER_NONCE, nonce)
            conn.setRequestProperty(TransferHmac.HEADER_TIMESTAMP, timestamp)
            conn.setRequestProperty(TransferHmac.HEADER_AUTH, mac)
        }

        fun headerLines(): String = "${TransferHmac.HEADER_NONCE}: $nonce\r\n${TransferHmac.HEADER_TIMESTAMP}: $timestamp\r\n${TransferHmac.HEADER_AUTH}: $mac\r\n"

        fun verifyServerHeader(value: String?): Boolean {
            val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: return true
            if (value.isNullOrBlank()) return false
            val expected = TransferHmac.serverProof(token, method, pathAndQuery, timestamp, nonce)
            return TransferHmac.constantTimeEquals(expected, value.trim().lowercase())
        }
    }

    fun applyLegacyTo(conn: java.net.HttpURLConnection) {
        val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: return
        conn.setRequestProperty("X-PJM-Token", token)
    }

    fun legacyHeaderLine(): String {
        val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: return ""
        return "X-PJM-Token: ${token.replace("\r", "").replace("\n", "")}\r\n"
    }

    /** 新电脑工具会回 X-PJM-Server-Auth（必须匹配），旧电脑工具不回该头则兼容放行。 */
    fun verifyCompatibleServerHeader(
        signed: Signed,
        value: String?,
    ) {
        if (!value.isNullOrBlank() && !signed.verifyServerHeader(value)) {
            throw TransferUploadException(TransferErrorKind.FATAL_AUTH, "服务端回证无效")
        }
    }

    /** 解析电脑上传响应：必须明确 ok:true，绝不再把 ok:false 的 HTTP 200 当成功。 */
    fun parseUploadReply(
        code: Int,
        text: String,
        serverTime: String?,
    ): Boolean {
        // kotlinx.serialization 是纯 Kotlin/JVM，非 Robolectric JVM 下同样可测；
        // 相比正则不会因为 error 文案里含 "ok": true 或转义字符而误判/截断。
        val obj = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
        val field = { name: String -> obj?.get(name)?.jsonPrimitive?.contentOrNull }
        val errorText = field("error")
        if (code == 401 || errorText == "auth") {
            throw TransferUploadException(TransferErrorKind.FATAL_AUTH, TransferErrorPolicy.describeAuthError(serverTime))
        }
        val ok = obj?.get("ok")?.jsonPrimitive?.contentOrNull == "true"
        if (code != 200 || !ok) {
            val reason = errorText?.takeIf { it.isNotBlank() } ?: "快速通道响应异常：HTTP $code"
            val kind = if (errorText == "auth") TransferErrorKind.FATAL_AUTH else TransferErrorPolicy.classify(reason)
            throw TransferUploadException(kind, reason)
        }
        return obj?.get("skipped")?.jsonPrimitive?.contentOrNull == "true"
    }

    fun sign(
        method: String,
        pathAndQuery: String,
    ): Signed? {
        val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: return null
        return Signed(TransferHmac.newNonce(), System.currentTimeMillis().toString(), method.uppercase(), pathAndQuery)
    }
}
