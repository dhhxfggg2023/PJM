package com.dhhxfggg.pjm.domain.ai.search

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 「这个地址能不能去访问」的唯一判定。
 *
 * ### 为什么收成一个对象
 * 同样的检查现在有两个调用方：AI 的 read_web_page 工具（模型给地址）、
 * 知识库的网页导入（用户粘地址）。两处各写一份的话，
 * 某一天补了一条拦截（比如云元数据地址 169.254.169.254）只会补在一处 ——
 * 另一条路径就成了缺口，而且**没有任何报错**。
 *
 * ### 拦住的是什么
 * - 非 http/https：`file:` / `content:` / `javascript:` / `intent:`。
 *   应用不能因为拿到一个字符串，就把它当本地资源或应用内动作去处理。
 * - 带用户名密码的地址：凭据会写进日志和请求头。
 * - 字面量内网/回环地址：本机服务（如传输服务）不该被外部内容探测。
 *   手机上拿不到 DNS 解析结果，域名解析到私网的情形拦不住 —— 这是已知边界。
 * - 地址里塞大段内容：`?data=<文件正文>` 能把内容送到任意主机。
 */
object WebUrlGuard {
    /** 链接长度上限 */
    const val MAX_URL_CHARS = 8_192

    /** URL 里 query + fragment 的字符上限：超过就不像正常的网页地址了 */
    const val MAX_QUERY_CHARS = 512

    sealed interface Verdict {
        data class Ok(
            val url: HttpUrl,
        ) : Verdict

        /** [host] 只在部分原因里有意义（例如内网地址），用于把话说具体 */
        data class Rejected(
            val reason: Reason,
            val host: String? = null,
        ) : Verdict
    }

    enum class Reason {
        /** 不是 http/https */
        SCHEME,

        /** 地址里带了用户名或密码 */
        CREDENTIALS,

        /** 太长 */
        TOO_LONG,

        /** 字面量内网/本机地址 */
        PRIVATE_HOST,

        /** query/fragment 里带了太多内容 */
        QUERY_TOO_LONG,
    }

    fun check(raw: String): Verdict {
        // toHttpUrlOrNull 对非 http/https 的 scheme 返回 null，
        // 所以这一处同时挡住了 file: / content: / javascript: / intent: 等。
        val parsed = raw.trim().toHttpUrlOrNull() ?: return Verdict.Rejected(Reason.SCHEME)
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return Verdict.Rejected(Reason.CREDENTIALS)
        }
        val normalized = parsed.toString()
        if (normalized.length > MAX_URL_CHARS) return Verdict.Rejected(Reason.TOO_LONG)
        if (isPrivateHost(parsed.host)) return Verdict.Rejected(Reason.PRIVATE_HOST, parsed.host)
        val payloadLength = parsed.query.orEmpty().length + parsed.fragment.orEmpty().length
        if (payloadLength > MAX_QUERY_CHARS) return Verdict.Rejected(Reason.QUERY_TOO_LONG)
        return Verdict.Ok(parsed)
    }

    /**
     * 主机是不是内网 / 本机地址。
     *
     * 只看**字面量** IP 与 `localhost`：手机上拿不到 DNS 解析结果，
     * 域名解析到私网的情形拦不住。能拦住的这一部分已经堵上了最常见的探测写法。
     */
    private fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h.endsWith(".localhost")) return true
        // IPv6 的本地地址
        if (h == "::1" || h == "::") return true
        if (h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80")) return true
        val parts = h.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return when {
            // 127.0.0.0/8 回环
            octets[0] == 127 -> true
            // 10.0.0.0/8
            octets[0] == 10 -> true
            // 172.16.0.0/12
            octets[0] == 172 && octets[1] in 16..31 -> true
            // 192.168.0.0/16
            octets[0] == 192 && octets[1] == 168 -> true
            // 169.254.0.0/16 含云元数据地址 169.254.169.254
            octets[0] == 169 && octets[1] == 254 -> true
            // 0.0.0.0
            octets[0] == 0 -> true
            else -> false
        }
    }
}
