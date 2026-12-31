package com.dhhxfggg.pjm.domain.sandbox

/**
 * 插件干跑（test_plugin）的 HTTP Trace 与脱敏诊断。
 *
 * 凭据明文绝不进 Trace：请求头里的 `<pjm-credential>` 占位符、Cookie、
 * Authorization、Token 一律以「已脱敏」标记替代；响应正文只截前若干字符。
 */
internal class DryRunTrace(
    private val maxBodyChars: Int = 400,
) {
    data class Entry(
        val url: String,
        val status: Int,
        val contentType: String,
        val bodySnippet: String,
        val error: String? = null,
    )

    val entries = mutableListOf<Entry>()

    fun record(
        url: String,
        status: Int,
        contentType: String,
        body: String,
        error: String? = null,
    ) {
        entries.add(
            Entry(
                url = url,
                status = status,
                contentType = contentType.take(80),
                bodySnippet = redact(body).take(maxBodyChars),
                error = error?.let(::redact),
            ),
        )
    }

    companion object {
        fun redact(text: String): String =
            text
                .replace(Regex("(?i)(authorization|cookie|token|api[_-]?key)\\s*[:=]\\s*[^\\s;&\",}]+"), "$1=***")
                .replace(SandboxHttpFetcher.CREDENTIAL_PLACEHOLDER, "***")
    }
}
