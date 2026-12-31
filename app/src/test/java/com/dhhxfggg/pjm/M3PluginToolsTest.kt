package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.PluginMatchHint
import com.dhhxfggg.pjm.domain.sandbox.DryRunTrace
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** M3 插件匹配、干跑脱敏与动态适配纯 JVM 单测。 */
class M3PluginToolsTest {
    private fun plugin(
        id: String,
        matchUrls: List<String> = emptyList(),
    ) = SandboxPlugin(
        id = id,
        name = id,
        description = "d",
        allowHosts = listOf("example.com"),
        script = "function run(i){return 'ok'}",
        matchUrls = matchUrls,
    )

    @Test
    fun matchPicksOnlyMatchingPluginsAndCapsLimit() {
        val plugins =
            listOf(
                plugin("a", listOf("https://example.com/item/")),
                plugin("b", listOf("https://other.com/")),
            )
        val matched = PluginMatchHint.match(plugins, "看看 https://example.com/item/42")
        assertEquals(listOf("a"), matched.map { it.id })
        assertTrue(PluginMatchHint.match(plugins, null).isEmpty())
        assertTrue(PluginMatchHint.match(plugins, "no url").isEmpty())
        assertTrue(PluginMatchHint.match(plugins, "https://example.com/item/42", limit = 0).isEmpty())
    }

    @Test
    fun renderIsNullWhenNoMatches() {
        assertEquals(null, PluginMatchHint.render(emptyList()))
        val text = PluginMatchHint.render(listOf(plugin("a")))
        assertTrue(text!!.contains("a"))
        assertTrue(text.contains("run_plugin"))
    }

    @Test
    fun traceRedactsCredentialsAndTruncatesBody() {
        val trace = DryRunTrace(maxBodyChars = 12)
        trace.record(
            url = "https://api.example.com/x",
            status = 200,
            contentType = "application/json",
            body = "Authorization: secret-token-123 Cookie: sid=abc <pjm-credential> " + "x".repeat(100),
        )
        val entry = trace.entries.single()
        assertFalse(entry.bodySnippet.contains("secret-token-123"))
        assertFalse(entry.bodySnippet.contains("sid=abc"))
        assertTrue(entry.bodySnippet.length <= 12)
    }

    @Test
    fun redactHandlesApiKeyAndPlaceholder() {
        val redacted = DryRunTrace.redact("api_key=sk-1234 <pjm-credential>")
        assertFalse(redacted.contains("sk-1234"))
        assertFalse(redacted.contains("<pjm-credential>"))
        assertTrue(redacted.contains("***"))
    }
}
