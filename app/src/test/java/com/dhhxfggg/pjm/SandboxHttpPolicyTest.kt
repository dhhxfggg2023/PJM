package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.sandbox.SandboxHttpPolicy
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 沙箱网络出口的白名单判定。
 *
 * 这是「铁盒子」唯一的出口，每一条拒绝理由都要有对应用例 ——
 * 规则写错不会崩溃，只会静默放行，所以判据必须是「这条必须被拒」。
 */
class SandboxHttpPolicyTest {
    private fun policy(vararg hosts: String) = SandboxHttpPolicy(allowlist = hosts.toSet())

    private fun rejected(
        policy: SandboxHttpPolicy,
        url: String,
    ): String {
        val verdict = policy.authorize(url)
        assertTrue("应当被拒：" + url + "，实际 " + verdict, verdict is SandboxHttpPolicy.Verdict.Rejected)
        return (verdict as SandboxHttpPolicy.Verdict.Rejected).reason
    }

    @Test
    fun allowedHostPasses() {
        val verdict = policy("api.example.com").authorize("https://api.example.com/list")
        assertTrue("verdict=" + verdict, verdict is SandboxHttpPolicy.Verdict.Allowed)
    }

    /** 后缀匹配会让 evil-example.com 命中 example.com，必须精确匹配。 */
    @Test
    fun lookalikeHostIsRejected() {
        rejected(policy("example.com"), "https://evil-example.com/x")
        rejected(policy("example.com"), "https://example.com.evil.net/x")
    }

    @Test
    fun subdomainIsNotInherited() {
        rejected(policy("example.com"), "https://api.example.com/x")
    }

    @Test
    fun hostMatchIsCaseInsensitive() {
        val verdict = policy("API.Example.COM").authorize("https://api.example.com/x")
        assertTrue("verdict=" + verdict, verdict is SandboxHttpPolicy.Verdict.Allowed)
    }

    @Test
    fun emptyAllowlistBlocksEverything() {
        rejected(policy(), "https://example.com/x")
    }

    @Test
    fun nonHttpSchemeIsRejected() {
        val p = policy("example.com")
        listOf("file:///etc/passwd", "content://x", "javascript:alert(1)", "ftp://example.com/x")
            .forEach { rejected(p, it) }
    }

    @Test
    fun privateHostIsRejected() {
        val p = policy("localhost", "127.0.0.1", "192.168.1.1")
        rejected(p, "http://127.0.0.1:8787/api/hello")
        rejected(p, "http://localhost:8787/x")
        rejected(p, "http://192.168.1.1/x")
    }

    @Test
    fun credentialsInUrlAreRejected() {
        rejected(policy("example.com"), "https://user:pass@example.com/x")
    }

    /** 配额耗尽必须拒绝，不能因为地址合法就继续放行。 */
    @Test
    fun requestBudgetIsEnforced() {
        val p = SandboxHttpPolicy(allowlist = setOf("example.com"), maxRequests = 2)
        assertTrue(p.authorize("https://example.com/1") is SandboxHttpPolicy.Verdict.Allowed)
        assertTrue(p.authorize("https://example.com/2") is SandboxHttpPolicy.Verdict.Allowed)
        assertTrue(p.authorize("https://example.com/3") is SandboxHttpPolicy.Verdict.Rejected)
    }

    /** 被拒的请求不消耗配额：否则一次打错地址就白丢一次机会。 */
    @Test
    fun rejectedRequestDoesNotConsumeBudget() {
        val p = SandboxHttpPolicy(allowlist = setOf("example.com"), maxRequests = 1)
        rejected(p, "https://evil.net/x")
        assertTrue("被拒不该扣配额", p.authorize("https://example.com/x") is SandboxHttpPolicy.Verdict.Allowed)
    }

    @Test
    fun singleResponseLimitIsEnforced() {
        val p = SandboxHttpPolicy(allowlist = setOf("example.com"), maxResponseBytes = 100)
        assertTrue(p.recordBytes(100))
        assertTrue("单次超限必须拒绝", !p.recordBytes(101))
    }

    @Test
    fun totalBytesLimitIsEnforced() {
        val p =
            SandboxHttpPolicy(
                allowlist = setOf("example.com"),
                maxResponseBytes = 100,
                maxTotalBytes = 150,
            )
        assertTrue(p.recordBytes(100))
        assertTrue("累计超限必须拒绝", !p.recordBytes(100))
    }

    @Test
    fun defaultsAreSane() {
        // 断言常量间的不变关系，而不是把字面量与常量对比（那只会随常量一起漂移）
        assertTrue("单次上限不该超过累计上限", SandboxHttpPolicy.MAX_RESPONSE_BYTES <= SandboxHttpPolicy.MAX_TOTAL_BYTES)
        assertTrue("请求与重定向预算必须为正", SandboxHttpPolicy.MAX_REQUESTS > 0 && SandboxHttpPolicy.MAX_REDIRECTS > 0)
    }
}
