package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.TransferAuthGuard
import com.dhhxfggg.pjm.domain.transfer.TransferHmac
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S21：传输 HMAC 双向挑战的纯 JVM 回归。
 *
 * 旧协议把固定令牌明文放在 X-PJM-Token 里，抓包即可重放；新协议每请求带 nonce+时间戳+方法/路径的 HMAC，
 * 服务端校验后回证 server HMAC，客户端验证服务端确实持有同一令牌。
 */
class TransferHmacChallengeTest {
    private val token = "0123456789abcdef0123456789abcdef"

    @Test
    fun hmacMatchesRfc4231TestVector() {
        // RFC 4231 Test Case 2: key = "Jefe", data = "what do ya want for nothing?"
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            TransferHmac.hmacHex("Jefe", "what do ya want for nothing?"),
        )
    }

    @Test
    fun pcLinkScriptUsesTheSameCanonicalVectors() {
        // 与 tools/pc-link/PJM-Link.ps1 的 Get-PjmHmacHex/Get-PjmAuthProof 实测输出对齐（2026-12-29，PowerShell 5.1）：
        // 换规范串、大小写或字段顺序时这里必须失败，避免手机端与电脑端静默不兼容。
        val path = "/api/files?category=&from=0&to=0"
        val nonce = "0123456789abcdef0123456789abcdef"
        val ts = "1700000000000"
        assertEquals(
            "f176c2bd18bf9aacf29ee8fe0b2d1e3e798b411b2884b251712b547b5e9f6f9e",
            TransferHmac.clientProof(token, "GET", path, ts, nonce),
        )
        assertEquals(
            "6412a13df2f375378a54cd7d38218382ee606aeb881933d1120e8d33565f0bda",
            TransferHmac.serverProof(token, "GET", path, ts, nonce),
        )
    }

    @Test
    fun clientAndServerProofsAreDistinctAndBindAllFields() {
        val c = TransferHmac.clientProof(token, "GET", "/api/files?limit=1", "1700000000000", "0123456789abcdef0123456789abcdef")
        val s = TransferHmac.serverProof(token, "GET", "/api/files?limit=1", "1700000000000", "0123456789abcdef0123456789abcdef")
        assertTrue("证明为 64 位 hex", TransferHmac.isHex(c, 64) && TransferHmac.isHex(s, 64))
        assertTrue("客户端证明与服务端证明不能相同（防反射）", c != s)
        assertTrue("改路径必须失效", c != TransferHmac.clientProof(token, "GET", "/api/file?path=x", "1700000000000", "0123456789abcdef0123456789abcdef"))
        assertTrue("改方法必须失效", c != TransferHmac.clientProof(token, "POST", "/api/files?limit=1", "1700000000000", "0123456789abcdef0123456789abcdef"))
        assertTrue("改时间戳必须失效", c != TransferHmac.clientProof(token, "GET", "/api/files?limit=1", "1700000000001", "0123456789abcdef0123456789abcdef"))
        assertTrue("改 nonce 必须失效", c != TransferHmac.clientProof(token, "GET", "/api/files?limit=1", "1700000000000", "1123456789abcdef0123456789abcdef"))
        assertTrue("改令牌必须失效", c != TransferHmac.clientProof("wrong", "GET", "/api/files?limit=1", "1700000000000", "0123456789abcdef0123456789abcdef"))
    }

    @Test
    fun guardAcceptsValidProofOnceAndRejectsReplayAndBadInputs() {
        val now = 1_700_000_000_000L
        val guard = TransferAuthGuard(clock = { now })
        val nonce = "0123456789abcdef0123456789abcdef"
        val ts = now.toString()

        fun headers(
            n: String = nonce,
            t: String = ts,
            proof: String = TransferHmac.clientProof(token, "GET", "/api/files", t, n),
        ) = mapOf(TransferHmac.HEADER_NONCE to n, TransferHmac.HEADER_TIMESTAMP to t, TransferHmac.HEADER_AUTH to proof)
        assertTrue("合法证明必须通过", guard.verifyAndRecord(token, "GET", "/api/files", headers()))
        val serverAuth = guard.responseHeaderLine()
        assertTrue("必须回证 server HMAC 响应头", serverAuth.contains(TransferHmac.serverProof(token, "GET", "/api/files", ts, nonce)))
        assertFalse("同一 nonce 重放必须拒绝", guard.verifyAndRecord(token, "GET", "/api/files", headers()))
        assertTrue("拒绝后不能残留上一次的回证", guard.responseHeaderLine().isEmpty())
        val n2 = "1123456789abcdef0123456789abcdef"
        assertFalse("过期时间戳必须拒绝", guard.verifyAndRecord(token, "GET", "/api/files", headers(n = n2, t = (now - 121_000).toString())))
        assertFalse("错误证明必须拒绝", guard.verifyAndRecord(token, "GET", "/api/files", headers(n = n2, proof = "0".repeat(64))))
        assertFalse("缺字段必须拒绝", guard.verifyAndRecord(token, "GET", "/api/files", mapOf(TransferHmac.HEADER_NONCE to n2)))
        assertFalse("非 hex nonce 必须拒绝", guard.verifyAndRecord(token, "GET", "/api/files", headers(n = "Z".repeat(32))))
        assertTrue("新 nonce 在时间窗内通过", guard.verifyAndRecord(token, "GET", "/api/files", headers(n = n2)))
    }
}
