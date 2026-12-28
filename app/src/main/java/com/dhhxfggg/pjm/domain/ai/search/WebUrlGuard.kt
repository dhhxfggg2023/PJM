package com.dhhxfggg.pjm.domain.ai.search

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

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

    fun check(raw: String): Verdict = checkInternal(raw, enforceQueryLimit = true)

    /**
     * 下载场景的判定：与 [check] 的区别只有**不限制 query 长度**。
     *
     * ### 为什么下载要另开一条
     *
     * query 长度限制防的是「把内容塞进 URL 外发」——
     * `?data=<文件正文>` 能把内容送到任意主机。这条规则的适用前提是
     * **地址来自用户或模型**。
     *
     * 下载安装包恰好相反：
     *  - 地址是本应用自己发布的 Release，走固定域名白名单；
     *  - 下载内容是 APK 本体，不是用户文件正文；
     *  - **query 里的长参数是必要的**：GitHub Release 的下载直链会 302 到
     *    `release-assets.githubusercontent.com/...`，query 里带着 800 多字符的
     *    签名参数（`sig` / `jwt` / `sp` / `sv` 等）。按 512 字符的阈值去卡，
     *    **每一次下载更新都会被拦下**，报「下载地址不可信，已阻止」——
     *    而那恰恰是 GitHub 链接的正常形态。
     *
     * 其余防护（scheme、凭据、内网/回环、URL 总长度）**全部保留**：
     * 放宽的只是长度，不是安全边界。
     */
    fun checkDownload(raw: String): Verdict = checkInternal(raw, enforceQueryLimit = false)

    private fun checkInternal(
        raw: String,
        enforceQueryLimit: Boolean,
    ): Verdict {
        // toHttpUrlOrNull 对非 http/https 的 scheme 返回 null，
        // 所以这一处同时挡住了 file: / content: / javascript: / intent: 等。
        val parsed = raw.trim().toHttpUrlOrNull() ?: return Verdict.Rejected(Reason.SCHEME)
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return Verdict.Rejected(Reason.CREDENTIALS)
        }
        val normalized = parsed.toString()
        if (normalized.length > MAX_URL_CHARS) return Verdict.Rejected(Reason.TOO_LONG)
        if (isPrivateHost(parsed.host)) return Verdict.Rejected(Reason.PRIVATE_HOST, parsed.host)
        if (enforceQueryLimit) {
            val payloadLength = parsed.query.orEmpty().length + parsed.fragment.orEmpty().length
            if (payloadLength > MAX_QUERY_CHARS) return Verdict.Rejected(Reason.QUERY_TOO_LONG)
        }
        return Verdict.Ok(parsed)
    }

    /**
     * 主机是不是内网 / 本机地址。
     *
     * 只看**字面量** IP 与 `localhost`：手机上拿不到 DNS 解析结果，
     * 域名解析到私网的情形拦不住。能拦住的这一部分已经堵上了最常见的探测写法。
     */
    private fun isPrivateHost(host: String): Boolean {
        val h =
            host
                .lowercase()
                .removePrefix("[")
                .removeSuffix("]")
                // 去掉全部尾点：`localhost..` 只去掉一个点还剩 `localhost.`，绕过后面的 localhost 判定。
                .trimEnd('.')
        if (h == "localhost" || h.endsWith(".localhost")) return true
        if (h.contains(':')) {
            // 解析失败按内网拒绝（fail-closed）：畸形 IPv6（如带 zone id 的写法）解析不了，
            // 但底层网络栈仍可能把它当回环/链路本地地址处理。
            val address = runCatching { InetAddress.getByName(h) }.getOrNull() ?: return true
            return isPrivateAddress(address)
        }
        val ipv4 = parseIpv4(h) ?: return false
        return isPrivateIpv4(ipv4)
    }

    internal fun isPrivateAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) {
            return true
        }
        if (address is Inet4Address) {
            return isPrivateIpv4(address.address.toLongIpv4())
        }
        if (address !is Inet6Address) return false
        val bytes = address.address
        // fc00::/7（Unique Local Address）；Java 的 isSiteLocal 只覆盖已废弃的 fec0::/10
        if ((bytes[0].toInt() and 0xFE) == 0xFC) return true
        if (bytes.size != 16) return false
        // IPv6 里可以内嵌一个 IPv4（末 4 字节）。两种常见前缀都必须查内嵌值：
        //  - IPv4-mapped       ::ffff:a.b.c.d      → ffff 在字节 10-11（前 10 字节全 0）
        //  - IPv4-translated   ::ffff:0:a.b.c.d    → ffff 在字节 8-9，字节 10-11 为 0
        // 只查第一种时，::ffff:0:127.0.0.1 会被当成公网放行 —— 那是回环地址，
        // 能让它去探测本机的传输服务。
        // Byte.toInt() 对 0xFF 得到 -1，必须 and 0xFF 归一到 0..255 再比。
        val u: (Int) -> Int = { bytes[it].toInt() and 0xFF }
        val mapped =
            (0 until 10).all { u(it) == 0 } && u(10) == 0xFF && u(11) == 0xFF
        val translated =
            (0 until 8).all { u(it) == 0 } &&
                u(8) == 0xFF &&
                u(9) == 0xFF &&
                u(10) == 0 &&
                u(11) == 0
        if (mapped || translated) {
            val v4 =
                ((bytes[12].toLong() and 0xFF) shl 24) or
                    ((bytes[13].toLong() and 0xFF) shl 16) or
                    ((bytes[14].toLong() and 0xFF) shl 8) or
                    (bytes[15].toLong() and 0xFF)
            return isPrivateIpv4(v4)
        }
        return false
    }

    /**
     * 把 inet_aton 风格的 IPv4 写法归一成一个 32 位无符号数。
     *
     * 支持 1~4 段、十进制/八进制/十六进制；`127.1`、`2130706433`、
     * `0x7f000001`、`0177.0.0.1` 都会归一到 127.0.0.1。
     */
    private fun parseIpv4(host: String): Long? {
        if (host.isBlank()) return null
        val parts = host.split('.')
        if (parts.size !in 1..4) return null
        val values = parts.map { parseIpv4Part(it) ?: return null }
        if (values.any { it < 0L || it > 0xFFFFFFFFL }) return null
        return when (values.size) {
            1 -> values[0]
            2 ->
                if (values[0] <= 0xFFL && values[1] <= 0xFFFFFFL) {
                    (values[0] shl 24) or values[1]
                } else {
                    null
                }
            3 ->
                if (values[0] <= 0xFFL && values[1] <= 0xFFL && values[2] <= 0xFFFFL) {
                    (values[0] shl 24) or (values[1] shl 16) or values[2]
                } else {
                    null
                }
            else ->
                if (values.all { it <= 0xFFL }) {
                    (values[0] shl 24) or (values[1] shl 16) or (values[2] shl 8) or values[3]
                } else {
                    null
                }
        }
    }

    private fun parseIpv4Part(raw: String): Long? {
        if (raw.isBlank() || raw.startsWith("+") || raw.startsWith("-")) return null
        val lower = raw.lowercase()
        val (radix, digits) =
            when {
                lower.startsWith("0x") -> 16 to lower.removePrefix("0x")
                lower.length > 1 && lower.startsWith("0") -> 8 to lower
                else -> 10 to lower
            }
        if (digits.isBlank()) return 0L
        return digits.toLongOrNull(radix)
    }

    private fun isPrivateIpv4(value: Long): Boolean {
        val a = ((value ushr 24) and 0xFF).toInt()
        val b = ((value ushr 16) and 0xFF).toInt()
        return when {
            a == 127 -> true // 127.0.0.0/8
            a == 10 -> true // 10.0.0.0/8
            a == 172 && b in 16..31 -> true // 172.16.0.0/12
            a == 192 && b == 168 -> true // 192.168.0.0/16
            a == 169 && b == 254 -> true // 169.254.0.0/16
            a == 0 -> true // 0.0.0.0/8
            a == 100 && b in 64..127 -> true // 100.64.0.0/10 CGNAT
            a == 198 && b in 18..19 -> true // 198.18.0.0/15 benchmark
            // 192.0.0.0/24：IETF 协议分配段，含 NAT64 与部分云的元数据代理，
            // 公网不可路由。放行它等于给探测本机服务留了一条口子。
            a == 192 && b == 0 -> true
            a in 224..239 -> true // 224.0.0.0/4 multicast
            a == 255 && b == 255 -> true // 255.255.255.0/24 broadcast range
            else -> false
        }
    }

    private fun ByteArray.toLongIpv4(): Long =
        ((this[0].toLong() and 0xFF) shl 24) or
            ((this[1].toLong() and 0xFF) shl 16) or
            ((this[2].toLong() and 0xFF) shl 8) or
            (this[3].toLong() and 0xFF)
}
