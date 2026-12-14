package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 链接能不能访问的唯一判定。
 *
 * 同一个判定同时管着两件事：AI 的读网页工具、知识库的网页导入。
 * 这里守住的是「哪些地址一定不能碰」—— 补漏一条就等于给两条路径同时开了口子。
 */
class WebUrlGuardTest {
    @Test
    fun publicHttpsIsAccepted() {
        val verdict = WebUrlGuard.check("https://example.com/a/b?q=1")
        assertTrue(verdict is WebUrlGuard.Verdict.Ok)
        assertEquals("https://example.com/a/b?q=1", (verdict as WebUrlGuard.Verdict.Ok).url.toString())
    }

    @Test
    fun nonHttpSchemesAreRejected() {
        listOf("file:///sdcard/a.txt", "content://x/y", "javascript:alert(1)", "intent://x").forEach { raw ->
            assertEquals(raw, WebUrlGuard.Reason.SCHEME, (WebUrlGuard.check(raw) as WebUrlGuard.Verdict.Rejected).reason)
        }
    }

    @Test
    fun credentialsInUrlAreRejected() {
        val verdict = WebUrlGuard.check("https://user:pass@example.com/")
        assertEquals(WebUrlGuard.Reason.CREDENTIALS, (verdict as WebUrlGuard.Verdict.Rejected).reason)
    }

    /**
     * 内网与回环地址。
     *
     * 明文 HTTP 白名单放行了 127.0.0.1（局域网服务走 adb reverse），
     * 所以「让应用去读 http://127.0.0.1:8787/」是真的能发生的 ——
     * 那是在探测本机的传输服务，能拿到令牌与其他应用的数据。
     */
    @Test
    fun privateAndLoopbackHostsAreRejected() {
        listOf(
            "http://127.0.0.1:8787/",
            "http://localhost/x",
            "http://10.1.2.3/",
            "http://172.16.0.9/",
            "http://192.168.1.1/",
            // 云元数据地址
            "http://169.254.169.254/latest/meta-data/",
            "http://[::1]/",
            // 数值简写：inet_aton 风格，不能只认点分四段
            "http://127.1/",
            "http://2130706433/",
            "http://0x7f000001/",
            "http://0177.0.0.1/",
            "http://[::ffff:127.0.0.1]/",
        ).forEach { raw ->
            val verdict = WebUrlGuard.check(raw)
            assertTrue(raw, verdict is WebUrlGuard.Verdict.Rejected)
            assertEquals(raw, WebUrlGuard.Reason.PRIVATE_HOST, (verdict as WebUrlGuard.Verdict.Rejected).reason)
        }
    }

    @Test
    fun longQueryIsRejectedBecauseItMayCarryFileContent() {
        val payload = "a".repeat(WebUrlGuard.MAX_QUERY_CHARS + 1)
        val verdict = WebUrlGuard.check("https://example.com/?data=" + payload)
        assertEquals(WebUrlGuard.Reason.QUERY_TOO_LONG, (verdict as WebUrlGuard.Verdict.Rejected).reason)
    }

    /**
     * SSRF 绕过向量。
     *
     * 这些都是把「看起来是公网」的地址偷偷指回本机/内网的经典写法。
     * 任何一条被放行，用户文件里的正文就可能被送进本机传输服务或云元数据。
     * 判据统一是「必须拒绝」—— 放行的那条会在这里直接红。
     */
    @Test
    fun ssrfBypassVectorsAreRejected() {
        listOf(
            "http://0.0.0.0/", // 泛地址
            "http://[::]/", // IPv6 未指定地址
            "http://127.0.0.1./", // 结尾点号
            "http://0x7f.1/", // 十六进制首段 + 简写
            "http://0177.1/", // 八进制首段 + 简写
            "http://2130706433./", // 纯十进制 + 尾点
            "http://[0:0:0:0:0:0:0:1]/", // IPv6 回环展开
            "http://[::ffff:0:127.0.0.1]/", // IPv4-mapped 变体
            "http://100.64.1.1/", // CGNAT 共享地址段
            "http://192.0.0.1/", // IETF 协议分配段
        ).forEach { raw ->
            val verdict = WebUrlGuard.check(raw)
            assertTrue("必须拒绝 SSRF 向量：$raw（实际 $verdict）", verdict is WebUrlGuard.Verdict.Rejected)
        }
    }
}
