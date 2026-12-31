package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin

/**
 * 插件 URL 自动匹配提示（M3）：每轮只挑与当前用户输入命中的插件，最多 [DEFAULT_LIMIT] 个，
 * 绝不把全部插件 schema 无脑注入每一轮对话（防止上下文预算被插件清单吃光）。
 */
internal object PluginMatchHint {
    const val DEFAULT_LIMIT = 8

    /** 用户输入里出现的 URL 命中哪些插件（match_urls 精确前缀/子串匹配）。 */
    fun match(
        plugins: List<SandboxPlugin>,
        userText: String?,
        limit: Int = DEFAULT_LIMIT,
    ): List<SandboxPlugin> {
        if (userText.isNullOrBlank()) return emptyList()
        val lower = userText.lowercase()
        return plugins
            .filter { p -> p.matchUrls.any { pattern -> pattern.isNotBlank() && lower.contains(pattern.lowercase()) } }
            .take(limit.coerceAtLeast(0))
    }

    /** 命中时的提示块：只给插件 id/名称与建议参数，不注入源码。 */
    fun render(matched: List<SandboxPlugin>): String? {
        if (matched.isEmpty()) return null
        return buildString {
            append("以下已安装插件匹配本轮消息里的链接，可直接用 run_plugin 调用（id 如下）：")
            matched.forEach { p ->
                append("\n- ")
                    .append(p.id)
                    .append("（")
                    .append(p.name)
                    .append("）")
            }
        }
    }
}
