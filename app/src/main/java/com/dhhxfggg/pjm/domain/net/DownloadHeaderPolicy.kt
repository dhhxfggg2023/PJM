package com.dhhxfggg.pjm.domain.net

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * 将自定义请求头应用到下载请求。
 *
 * 凭据占位符 <pjm-credential> 仅在「入口与当前 URL 同 origin 且均为 HTTPS 443」时替换；
 * 凭据永远不允许以明文形式出现在下载器参数或跨源重定向中。
 */
internal fun applyHeaders(
    builder: Request.Builder,
    request: DownloadRequest,
): Request.Builder {
    if (request.headers.isEmpty()) return builder
    val start = request.url.toHttpUrl()
    val target = builder.build().url
    val credentialOrigin =
        start.scheme == "https" &&
            start.port == 443 &&
            start.host == target.host &&
            target.scheme == "https" &&
            target.port == 443
    for ((key, value) in request.headers) {
        if (key.isBlank() || value.contains('\r') || value.contains('\n')) continue
        val safe = if (value == "<pjm-credential>" && !credentialOrigin) "" else value
        if (safe.isNotEmpty()) builder.header(key, safe)
    }
    return builder
}
