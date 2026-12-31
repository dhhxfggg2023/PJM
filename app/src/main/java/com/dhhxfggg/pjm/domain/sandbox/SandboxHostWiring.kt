package com.dhhxfggg.pjm.domain.sandbox

import com.dhhxfggg.pjm.domain.agent.host.HostNetFetch
import com.dhhxfggg.pjm.domain.agent.host.HostPlatform
import com.dhhxfggg.pjm.domain.agent.host.NetFetchOutcome
import com.dhhxfggg.pjm.domain.agent.host.TaintSet
import com.dhhxfggg.pjm.domain.ai.OutboundLeakDetector

/** 把 manifest 声明的权限接到宿主平台；返回 null 表示当前运行没有平台适配器（只能跑纯工具）。 */
fun interface SandboxHostFactory {
    fun platformFor(plugin: SandboxPlugin): HostPlatform?
}

/**
 * 出站前统一过 taint 比对：`http.request` 与 `pjm.cabinet.importUrl` / `importBatch` / `http.requestToHandle`
 * 共用这一层。比对规则复用 [OutboundLeakDetector] 的既有实现，不另写一套。
 */
internal class TaintingHttpFetcher(
    private val delegate: HttpFetcher,
    private val taint: TaintSet,
) : HttpFetcher {
    override suspend fun fetchWithBudget(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Long,
    ): SandboxHttpFetcher.Outcome {
        val outbound =
            buildString {
                append(url).append('\n')
                headers.forEach { (key, value) -> append(key).append(": ").append(value).append('\n') }
                if (body != null) append(body)
            }
        if (taint.leaks(outbound)) return SandboxHttpFetcher.Outcome.Failed(OutboundLeakDetector.BLOCKED_REASON)
        return delegate.fetchWithBudget(url, method, headers, body, timeoutMs)
    }
}

/** 把沙箱抓取器适配成宿主总线的网络出口；字节与状态码原样转交，不做第二套判断。 */
internal fun HttpFetcher.asHostNetFetch(): HostNetFetch =
    { url, method, headers, body, timeoutMs ->
        when (val outcome = fetchWithBudget(url, method, headers, body, timeoutMs)) {
            is SandboxHttpFetcher.Outcome.Ok ->
                NetFetchOutcome(
                    ok = true,
                    status = outcome.status,
                    bytes = outcome.bytes,
                    contentType = outcome.contentType,
                    finalUrl = outcome.finalUrl,
                )
            is SandboxHttpFetcher.Outcome.Failed -> NetFetchOutcome(ok = false, error = outcome.reason)
        }
    }
