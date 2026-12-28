package com.dhhxfggg.pjm.domain.transfer

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 传输通道的 HMAC-SHA256 双向认证原语；Android 与电脑端 PJM-Link 共用同一套规范串。
 * 旧协议每请求明文携带固定 X-PJM-Token（bearer，可被抓包重放）；新协议只发送 HMAC 证明：
 * 客户端用随机 nonce + 时间戳 + 方法/路径签名（挑战服务端），服务端回证 HMAC（证明持有同一令牌）。
 */
internal object TransferHmac {
    const val VERSION = "pjm-hmac-v1"
    const val HEADER_NONCE = "x-pjm-nonce"
    const val HEADER_TIMESTAMP = "x-pjm-timestamp"
    const val HEADER_AUTH = "x-pjm-auth"
    const val HEADER_SERVER_AUTH = "x-pjm-server-auth"
    const val MAX_CLOCK_SKEW_MS = 120_000L

    fun hmacHex(
        token: String,
        message: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(message.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun clientProof(
        token: String,
        method: String,
        pathAndQuery: String,
        timestamp: String,
        nonce: String,
    ): String = hmacHex(token, "$VERSION\nclient\n${method.uppercase()}\n$pathAndQuery\n$timestamp\n$nonce")

    fun serverProof(
        token: String,
        method: String,
        pathAndQuery: String,
        timestamp: String,
        nonce: String,
    ): String = hmacHex(token, "$VERSION\nserver\n${method.uppercase()}\n$pathAndQuery\n$timestamp\n$nonce")

    fun constantTimeEquals(
        a: String,
        b: String,
    ): Boolean = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    fun newNonce(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    fun isHex(
        value: String?,
        length: Int,
    ): Boolean = value != null && value.length == length && value.all { it in '0'..'9' || it in 'a'..'f' }
}
