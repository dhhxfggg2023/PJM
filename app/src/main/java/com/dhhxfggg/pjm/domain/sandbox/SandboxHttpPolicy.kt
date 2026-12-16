package com.dhhxfggg.pjm.domain.sandbox

import com.dhhxfggg.pjm.domain.ai.search.WebUrlGuard
import okhttp3.HttpUrl

/**
 * 沙箱脚本能访问哪些地址、能用多少次、能拿多少字节。
 *
 * ### 为什么安全判定在 Kotlin 而不是 native
 * 这里是「铁盒子」唯一的出口，规则必须能被 JVM 单测穷举：域名白名单、
 * 逐跳重定向、请求与字节预算。native 只负责转发调用，不做判断 ——
 * 写在 C++ 里的规则改一次就要跑设备测试，成本高到没人愿意改。
 *
 * ### 白名单是精确匹配，不是后缀匹配
 * 后缀匹配（`endsWith`）会让 `evil-example.com` 命中 `example.com`。
 * 子域名要显式列出，不自动继承父域。
 */
internal class SandboxHttpPolicy(
    /** 允许访问的主机名（小写、精确匹配）；空集合表示不允许任何网络 */
    allowlist: Set<String>,
    /**
     * 「这个地址能不能访问」的判定。
     *
     * 生产环境永远是 [WebUrlGuard.check]：它拦住回环、内网、带凭据的地址。
     * 参数化出来只有一个用途 —— **测试**。MockWebServer 只能监听 127.0.0.1，
     * 而 WebUrlGuard 正确地拒绝回环，于是「正常路径」的用例根本发不出请求。
     *
     * 不给这个口子的话，测试只有两条路：改成打真实站点（不可靠、要联网），
     * 或者放宽 WebUrlGuard（那是在拆掉真正的安全边界）。两者都比一个
     * 只影响测试的注入点更糟。
     *
     * 默认值就是生产行为，所以调用方不传时行为完全不变。
     */
    private val guard: (String) -> WebUrlGuard.Verdict = WebUrlGuard::check,
    private val maxRequests: Int = MAX_REQUESTS,
    private val maxResponseBytes: Long = MAX_RESPONSE_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val maxRedirects: Int = MAX_REDIRECTS,
) {
    private val hosts: Set<String> = allowlist.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    private var requests = 0
    private var bytes = 0L

    /** 一次请求的裁决；拒绝理由直接回给脚本，让它自己决定怎么处理 */
    sealed interface Verdict {
        data class Allowed(
            val url: HttpUrl,
        ) : Verdict

        data class Rejected(
            val reason: String,
        ) : Verdict
    }

    /**
     * 判定一个地址能不能访问，并消耗一次请求配额。
     *
     * 先查预算再查地址：配额耗尽时不该因为地址合法就放行。
     */
    fun authorize(raw: String): Verdict {
        if (hosts.isEmpty()) return Verdict.Rejected("这个插件没有声明任何可访问的主机")
        if (requests >= maxRequests) return Verdict.Rejected("请求次数已用完（上限 " + maxRequests + " 次）")
        return when (val verdict = guard(raw)) {
            is WebUrlGuard.Verdict.Rejected -> Verdict.Rejected(verdict.reason.describeForScript())
            is WebUrlGuard.Verdict.Ok -> {
                val host = verdict.url.host.lowercase()
                if (host !in hosts) {
                    Verdict.Rejected("不允许访问 " + host + "（未在插件声明的主机里）")
                } else {
                    requests++
                    Verdict.Allowed(verdict.url)
                }
            }
        }
    }

    /** 记一次响应体积；超预算返回 false，调用方必须中止 */
    fun recordBytes(count: Long): Boolean {
        if (count > maxResponseBytes) return false
        bytes += count
        return bytes <= maxTotalBytes
    }

    val requestBudget: Int get() = maxRequests

    val responseLimit: Long get() = maxResponseBytes

    val redirectLimit: Int get() = maxRedirects

    companion object {
        /** 单脚本请求上限：网盘解析通常 3-10 次，30 次足够且不至于变成爬虫 */
        const val MAX_REQUESTS = 30

        /** 单响应上限 2MB：直链列表远小于这个数 */
        const val MAX_RESPONSE_BYTES = 2L * 1024 * 1024

        /** 单脚本累计响应上限 10MB */
        const val MAX_TOTAL_BYTES = 10L * 1024 * 1024

        const val MAX_REDIRECTS = 5

        /** 单脚本墙钟上限 10 秒：SandboxPluginRunner 与 AI 规范共用同一口径 */
        const val RUN_TIMEOUT_MS = 10_000

        /** 单脚本内存上限 8MB：QuickJsEngine 与 AI 规范共用同一口径 */
        const val RUN_MEMORY_MB = 8
    }
}

/** 给脚本看的拒绝理由：不暴露内部枚举名 */
private fun WebUrlGuard.Reason.describeForScript(): String =
    when (this) {
        WebUrlGuard.Reason.SCHEME -> "只支持 http/https 地址"
        WebUrlGuard.Reason.CREDENTIALS -> "地址里不能带用户名密码"
        WebUrlGuard.Reason.TOO_LONG -> "地址太长"
        WebUrlGuard.Reason.PRIVATE_HOST -> "不能访问内网或本机地址"
        WebUrlGuard.Reason.QUERY_TOO_LONG -> "地址里带的参数太多"
    }
