package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.sandbox.PluginPermission
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** M3 插件 manifest 扩展、权限 Diff 与编解码纯 JVM 单测。 */
class M3PluginManifestTest {
    private fun base() =
        SandboxPlugin(
            id = "net.example.demo",
            name = "示例",
            description = "读取公开接口",
            allowHosts = listOf("api.example.com"),
            script = "function run(i){return 'ok';}",
        )

    @Test
    fun defaultsAreBackwardCompatible() {
        val p = base()
        assertTrue(p.validate().isEmpty())
        assertEquals("1.0.0", p.version)
        assertEquals(listOf("net:http"), p.permissions)
        assertEquals(emptyList<String>(), p.matchUrls)
        assertEquals(null, p.inputSchema)
        assertEquals(1, p.minHostApi)
    }

    @Test
    fun codecRoundTripsExtendedFields() {
        val p =
            base().copy(
                version = "1.2.0",
                permissions = listOf(PluginPermission.NET_HTTP, PluginPermission.CABINET_WRITE),
                matchUrls = listOf("https://example.com/item/*"),
                inputSchema = "{\"type\":\"object\",\"properties\":{}}",
                timeoutMs = 30_000,
                minHostApi = 1,
            )
        when (val parsed = SandboxPluginCodec.decode(SandboxPluginCodec.encode(p))) {
            is SandboxPluginCodec.Parsed.Ok -> assertEquals(p, parsed.plugin)
            is SandboxPluginCodec.Parsed.Invalid -> error(parsed.problem)
        }
    }

    @Test
    fun legacyManifestWithoutNewFieldsStillDecodes() {
        val raw = """{"id":"net.example.demo","name":"示例","description":"x","allow_hosts":["api.example.com"],"script":"function run(i){return 'ok';}"}"""
        assertTrue(SandboxPluginCodec.decode(raw) is SandboxPluginCodec.Parsed.Ok)
    }

    @Test
    fun invalidExtendedFieldsAreRejected() {
        assertTrue(base().copy(version = "bad").validate().any { it.contains("version") })
        assertTrue(base().copy(permissions = listOf("evil:root")).validate().any { it.contains("permissions") })
        assertTrue(base().copy(minHostApi = 99).validate().any { it.contains("minHostApi") })
        assertTrue(base().copy(timeoutMs = 0).validate().any { it.contains("timeoutMs") })
        assertTrue(base().copy(inputSchema = "{broken").validate().any { it.contains("input_schema") })
    }

    @Test
    fun permissionDiffHighlightsExpansion() {
        val old = base()
        val new =
            base().copy(
                allowHosts = listOf("api.example.com", "new.example.com"),
                credentialHosts = listOf("api.example.com"),
                permissions = listOf(PluginPermission.NET_HTTP, PluginPermission.CABINET_DELETE),
            )
        val diff = PluginPermission.diff(old, new)
        assertTrue(diff.hasExpansion)
        assertTrue(diff.added.contains(PluginPermission.CABINET_DELETE))
        assertTrue(diff.added.contains("net:http:new.example.com"))
        assertTrue(diff.added.contains("net:credential:api.example.com"))
        assertFalse(PluginPermission.diff(new, new).hasExpansion)
    }

    @Test
    fun actionClassUsesStrictestPermission() {
        assertEquals(AiActionClass.READ_META, PluginPermission.actionClassOf(listOf(PluginPermission.CABINET_READ_META)))
        assertEquals(AiActionClass.READ_CONTENT, PluginPermission.actionClassOf(listOf(PluginPermission.CABINET_READ_CONTENT)))
        assertEquals(AiActionClass.WRITE_CONTENT, PluginPermission.actionClassOf(listOf(PluginPermission.CABINET_WRITE)))
        assertEquals(AiActionClass.DOWNLOAD, PluginPermission.actionClassOf(listOf(PluginPermission.NET_HTTP, PluginPermission.CABINET_WRITE)))
        assertEquals(AiActionClass.DELETE, PluginPermission.actionClassOf(listOf(PluginPermission.CABINET_DELETE)))
        assertEquals(AiActionClass.SYSTEM, PluginPermission.actionClassOf(listOf(PluginPermission.SHIZUKU_FS)))
    }
}
