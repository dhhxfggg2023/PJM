package com.dhhxfggg.pjm.domain.ai.search

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * 只允许解析到公网地址的 OkHttp [Dns]，封堵 DNS rebinding 与「公网域名指向内网」的 SSRF。
 *
 * [WebUrlGuard] 在建立请求前只能检查 URL 里的字面量主机；域名真正解析到 127.0.0.1、
 * 10/8、169.254.169.254、IPv6 回环/唯一本地等私网地址发生在建连前一刻。OkHttp 的所有请求都会
 * 经过 [Dns.lookup]，在这里检查解析结果（任一答案为私网/组播/广播/回环即整体拒绝，fail-closed），
 * 可以挡住 rebinding、DNS 轮换与多答案里夹带私网地址。
 *
 * @param delegate 底层解析器；默认系统 DNS。测试可注入固定答案。
 * @param allowExplicitLoopback 仅当主机名本身就是回环字面量（localhost/127.0.0.1/::1）时放行；
 *   普通域名解析到回环仍被拒绝。PJM 的生产直连路径均保持 false。
 */
class PublicOnlyDns(
    private val delegate: Dns = Dns.SYSTEM,
    private val allowExplicitLoopback: Boolean = false,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty()) throw UnknownHostException("No addresses for $hostname")
        if (allowExplicitLoopback && isExplicitLoopbackHost(hostname)) {
            // 明确声明的回环主机只允许回环答案；若被解析到其他私网地址同样拒绝。
            if (addresses.all { it.isLoopbackAddress }) return addresses
            throw UnknownHostException("$hostname resolved to unexpected non-loopback address")
        }
        val privateAddress = addresses.firstOrNull { WebUrlGuard.isPrivateAddress(it) }
        if (privateAddress != null) {
            throw UnknownHostException("$hostname resolved to non-public address: ${privateAddress.hostAddress}")
        }
        return addresses
    }

    private fun isExplicitLoopbackHost(hostname: String): Boolean {
        val h =
            hostname
                .lowercase()
                .trimEnd('.')
                .removePrefix("[")
                .removeSuffix("]")
        return h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "0:0:0:0:0:0:0:1"
    }
}
