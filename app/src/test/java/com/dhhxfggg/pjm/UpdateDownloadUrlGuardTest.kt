package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 更新下载的地址判定。
 *
 * ### 缺陷背景
 *
 * 应用内更新从 GitHub Release 下载 APK，走
 * [com.dhhxfggg.pjm.domain.net.SegmentedDownloader]。
 * GitHub 的下载直链会 302 到
 * `release-assets.githubusercontent.com/github-production-release-asset/...`
 * ——**query 里带着 800 多字符的签名参数**（`sig` / `jwt` / `sp` / `sv` 等）。
 *
 * 而下载器每一跳重定向都要过 [WebUrlGuard.check]，其中有条规则是
 * 「query + fragment 不得超过 512 字符」，理由是防止把文件正文塞进 URL 外发。
 *
 * 结果：**每一次下载更新都会被这条规则拦下**，报「下载地址不可信，已阻止」——
 * 而这恰恰是 GitHub 链接的正常形态，不是伪造的地址。
 *
 * ### 为什么下载场景可以放宽这条规则
 *
 * query 长度限制防的是「内容外发」，它的前提是**URL 指向的是用户/模型给的地址**。
 * 下载更新恰好相反：
 *  - 地址来自本应用自己发布的 Release，走固定域名白名单；
 *  - 下载的内容是 APK 本体，不是用户文件正文；
 *  - 签名参数在 query 里是**必要的**，不是塞内容的通道。
 *
 * 所以下载场景要保留的是 SSRF 防护（内网/回环/凭据/非 http 协议），
 * 放宽的只是 query 长度。
 *
 * ### 为什么接线要用源码级断言钉住
 *
 * 缺陷在**接线**上（更新模块选了哪个守卫），不在下载器本身。
 * 而端到端测试盖不住它：MockWebServer 只能监听回环地址，
 * 生产守卫正确地拒绝回环，所以端到端必须注入替身下载器 ——
 * **注入就等于绕过了接线**，接线改回去时端到端测试照样绿。
 *
 * 因此接线用源码级断言钉住（与仓库里 AiSentPayloadTest 同一手法），
 * 行为用纯函数断言钉住。
 */
class UpdateDownloadUrlGuardTest {
    /**
     * GitHub Release 附件的真实重定向 URL（形状取自实际响应）。
     *
     * query 长度 800+ 字符，远超 [WebUrlGuard.MAX_QUERY_CHARS]。
     */
    private val githubAssetRedirect =
        "https://release-assets.githubusercontent.com/github-production-release-asset/" +
            "1358216388/015d5c8b-e7b8-499e-a15d-49c9f3beeca9" +
            "?sp=r&sv=2018-11-09&sr=b&spr=https&se=2026-12-18T10%3A31%3A34Z" +
            "&rscd=attachment%3B+filename%3DPJM-2.2.11.apk" +
            "&rsct=application%2Fvnd.android.package-archive" +
            "&skoid=96c2d410-5711-43a1-aedd-ab1947aa7ab0" +
            "&sktid=398a6654-997b-47e9-b12b-9515b896b4de" +
            "&skt=2026-12-18T09%3A30%3A36Z&ske=2026-12-18T10%3A31%3A34Z" +
            "&sks=b&skv=2018-11-09&sig=jGvdcx0z3DYqRXsbkMb6lZ0v7PVNn4td%2Ffb69OGk9jE%3D" +
            "&jwt=eyJ0eXAiOiJKV1QiLCJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJnaXRodWIuY29tIiwia2V5Ijoia2V5MSJ9" +
            "&response-content-disposition=attachment%3B+filename%3DPJM-2.2.11.apk" +
            "&response-content-type=application%2Fvnd.android.package-archive"

    /** 下载判定必须放过 GitHub 的重定向 URL —— 这正是被拦的那一跳。 */
    @Test
    fun downloadCheckAcceptsTheSignedRedirect() {
        val verdict = WebUrlGuard.checkDownload(githubAssetRedirect)
        assertTrue(
            "GitHub Release 的重定向 URL 必须能过下载判定（实际 $verdict）",
            verdict is WebUrlGuard.Verdict.Ok,
        )
    }

    /**
     * 两个守卫必须**只在 query 长度这条上有差别**。
     *
     * 这条同时钉住两件事：普通网页判定仍然拒绝超长 query（那条防护没废），
     * 而下载判定放过它。
     */
    @Test
    fun onlyTheQueryLengthRuleDiffersBetweenTheTwoGuards() {
        val web = WebUrlGuard.check(githubAssetRedirect)
        assertTrue("普通网页判定仍应拒绝超长 query", web is WebUrlGuard.Verdict.Rejected)
        assertEquals(
            WebUrlGuard.Reason.QUERY_TOO_LONG,
            (web as WebUrlGuard.Verdict.Rejected).reason,
        )
        assertTrue("下载判定必须放过它", WebUrlGuard.checkDownload(githubAssetRedirect) is WebUrlGuard.Verdict.Ok)
    }

    /** 放宽长度不能顺带放开 SSRF：内网与回环在下载场景下同样必须拒绝。 */
    @Test
    fun downloadCheckStillRejectsPrivateAndLoopbackHosts() {
        listOf(
            "https://127.0.0.1/a?x=1",
            "https://localhost/a?x=1",
            "https://10.1.2.3/a?x=1",
            "https://192.168.1.1/a?x=1",
            "https://169.254.169.254/latest/meta-data/?x=1",
            "https://2130706433/a?x=1",
            "https://[::1]/a?x=1",
        ).forEach { raw ->
            val verdict = WebUrlGuard.checkDownload(raw)
            assertTrue("下载判定必须拒绝内网地址：$raw", verdict is WebUrlGuard.Verdict.Rejected)
            assertEquals(raw, WebUrlGuard.Reason.PRIVATE_HOST, (verdict as WebUrlGuard.Verdict.Rejected).reason)
        }
    }

    /** 非 http 协议与带凭据的地址同样要拒。 */
    @Test
    fun downloadCheckStillRejectsBadSchemesAndCredentials() {
        assertEquals(
            WebUrlGuard.Reason.SCHEME,
            (WebUrlGuard.checkDownload("file:///sdcard/a.apk") as WebUrlGuard.Verdict.Rejected).reason,
        )
        assertEquals(
            WebUrlGuard.Reason.CREDENTIALS,
            (WebUrlGuard.checkDownload("https://u:p@example.com/a") as WebUrlGuard.Verdict.Rejected).reason,
        )
    }

    /** 总长度上限仍然生效：签名参数不会无限长。 */
    @Test
    fun downloadCheckStillEnforcesTheTotalUrlLengthLimit() {
        val tooLong = "https://example.com/?" + "a".repeat(WebUrlGuard.MAX_URL_CHARS)
        assertEquals(
            WebUrlGuard.Reason.TOO_LONG,
            (WebUrlGuard.checkDownload(tooLong) as WebUrlGuard.Verdict.Rejected).reason,
        )
    }

    /**
     * 生产守卫在**真实重定向那一跳**上的判定。
     *
     * 这条模拟的是 [com.dhhxfggg.pjm.domain.net.SegmentedDownloader] 跟重定向时
     * 走的那段逻辑（`guard(next.toString())`）：
     * 判定为 Ok 就继续跟随，为 Rejected 就抛 UnsafeRedirectException ——
     * 界面于是显示「下载地址不可信，已阻止」。
     *
     * 端到端测试（真发 HTTP）在这里替代不了它：MockWebServer 只能监听回环，
     * 生产守卫正确地拒绝回环，于是端到端必须注入替身下载器，
     * **注入就绕过了接线**。这条纯函数断言才是「那一跳会通过」的真实证据。
     */
    @Test
    fun productionGuardLetsTheRedirectHopThrough() {
        val verdict = WebUrlGuard.checkDownload(githubAssetRedirect)

        // 与 SegmentedDownloader 的重定向分支同形：Ok 才继续跟随
        val follows = verdict is WebUrlGuard.Verdict.Ok
        assertTrue(
            "生产守卫必须放行 GitHub 的重定向，否则每一跳都被拦下（实际 $verdict）",
            follows,
        )
    }

    /**
     * 源码级守卫：更新下载必须用 [WebUrlGuard.checkDownload]，不能用 [WebUrlGuard.check]。
     *
     * 这条守的是**接线**本身 —— 端到端测试盖不住它（见类注释）。
     */
    @Test
    fun updateDownloaderMustUseTheDownloadFlavouredGuard() {
        val source =
            java.io
                .File("src/main/java/com/dhhxfggg/pjm/domain/util/UpdateChecker.kt")
                .readText(Charsets.UTF_8)

        assertTrue(
            "更新下载必须用 checkDownload：GitHub 重定向 URL 带着 800 多字符的签名参数",
            source.contains("WebUrlGuard::checkDownload"),
        )
        assertFalse(
            "更新下载不得用 check：query 长度规则会拦掉 GitHub 的签名参数",
            source.contains("guard = WebUrlGuard::check,"),
        )
    }
}
