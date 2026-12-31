package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.sandbox.PluginPermission
import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import com.dhhxfggg.pjm.domain.sandbox.SandboxPluginCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M4 §6.7 三个黄金模板守卫：从给 AI 的规范里抽出模板 JSON，必须能被 manifest 编解码器解析、
 * 通过全部自检，且声明的权限都在 PluginPermission.ALL 里。模板写错等于教模型写出装不上的包。
 */
class M4GoldenTemplateTest {
    private val spec: String get() = SandboxPlugin.AI_SPEC

    /** 从规范文本里按 `{`/`}` 配对抽出紧跟在标题行后的 JSON 对象。 */
    private fun templateAfter(heading: String): String {
        val start = spec.indexOf(heading)
        assertTrue("规范里缺少模板标题：$heading", start >= 0)
        val braceStart = spec.indexOf('{', start)
        assertTrue("标题后没有 JSON 对象：$heading", braceStart >= 0)
        var depth = 0
        var inString = false
        var escaped = false
        for (i in braceStart until spec.length) {
            val c = spec[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return spec.substring(braceStart, i + 1)
                    }
                }
            }
        }
        error("模板 JSON 未闭合：$heading")
    }

    private fun parse(template: String): SandboxPlugin {
        val parsed = SandboxPluginCodec.decode(template)
        assertTrue("模板必须能通过 manifest 编解码：$parsed", parsed is SandboxPluginCodec.Parsed.Ok)
        return (parsed as SandboxPluginCodec.Parsed.Ok).plugin
    }

    @Test
    fun specOffersThreeGoldenTemplates() {
        listOf("黄金模板 1", "黄金模板 2", "黄金模板 3").forEach { heading ->
            assertTrue("规范缺少 $heading", spec.contains(heading))
        }
    }

    // 模板 1：公开接口 → importUrl 入库
    @Test
    fun templateOneIsPublicApiImportUrl() {
        val plugin = parse(templateAfter("黄金模板 1"))
        assertEquals("net.example.feedsave", plugin.id)
        assertEquals(listOf("api.example.com"), plugin.allowHosts)
        assertTrue("模板 1 不需要凭据", plugin.credentialHosts.isEmpty())
        assertEquals(setOf(PluginPermission.NET_HTTP, PluginPermission.CABINET_WRITE), plugin.permissions.toSet())
        assertTrue(plugin.script.contains("pjm.cabinet.importUrl"))
        assertTrue("模板 1 应声明 run(input)", plugin.script.contains("function run(input)"))
        assertFalse("模板 1 不应索要凭据主机", plugin.credentialHosts.any { it in plugin.allowHosts && it in plugin.normalizedCredentialHosts() })
    }

    // 模板 2：带 Referer + <pjm-credential> 的 importBatch
    @Test
    fun templateTwoUsesRefererAndCredentialPlaceholder() {
        val plugin = parse(templateAfter("黄金模板 2"))
        assertEquals("net.example.gallery", plugin.id)
        assertEquals(listOf("img.example.com"), plugin.allowHosts)
        assertEquals(listOf("img.example.com"), plugin.credentialHosts)
        assertEquals(setOf(PluginPermission.NET_HTTP, PluginPermission.CABINET_WRITE), plugin.permissions.toSet())
        assertTrue(plugin.script.contains("pjm.cabinet.importBatch"))
        assertTrue("模板 2 必须演示 Referer", plugin.script.contains("Referer"))
        assertTrue("模板 2 必须使用 <pjm-credential> 占位符", plugin.script.contains("<pjm-credential>"))
        assertFalse("凭据不能明文拼在脚本里", plugin.script.contains("Authorization: '") && plugin.script.contains("Bearer "))
    }

    // 模板 3：纯本地 query → setTags，不需要网络权限
    @Test
    fun templateThreeIsPurelyLocalWithoutNetPermission() {
        val plugin = parse(templateAfter("黄金模板 3"))
        assertEquals("local.example.organizer", plugin.id)
        assertTrue(plugin.allowHosts.isEmpty())
        assertTrue(plugin.credentialHosts.isEmpty())
        assertFalse("模板 3 不应声明网络权限", plugin.permissions.contains(PluginPermission.NET_HTTP))
        assertEquals(setOf(PluginPermission.CABINET_READ_META, PluginPermission.CABINET_WRITE), plugin.permissions.toSet())
        assertTrue(plugin.script.contains("pjm.cabinet.query"))
        assertTrue(plugin.script.contains("pjm.cabinet.setTags"))
    }

    @Test
    fun everyTemplatePermissionIsDeclaredInPluginPermissionAll() {
        for (heading in listOf("黄金模板 1", "黄金模板 2", "黄金模板 3")) {
            val plugin = parse(templateAfter(heading))
            assertTrue("$heading 没声明权限", plugin.permissions.isNotEmpty())
            val unknown = plugin.permissions - PluginPermission.ALL
            assertTrue("$heading 含未知权限：$unknown", unknown.isEmpty())
            val text = plugin.permissions.joinToString("、")
            assertTrue("$heading 的 permissions 不在 PluginPermission.ALL", text.isNotEmpty())
        }
    }

    @Test
    fun templatesRoundTripThroughCodec() {
        for (heading in listOf("黄金模板 1", "黄金模板 2", "黄金模板 3")) {
            val original = parse(templateAfter(heading))
            val again = parse(SandboxPluginCodec.encode(original))
            assertEquals("$heading 编码后再解码必须等价", original, again)
        }
    }

    @Test
    fun specMentionsHostApiVersionAndPermissionsModel() {
        assertTrue("规范必须写明 pjm.hostApiVersion", spec.contains("pjm.hostApiVersion"))
        assertTrue("规范必须说明未声明权限会被拒绝", spec.contains("权限") && spec.contains("拒绝"))
        assertTrue("规范必须列出 pjm 命名空间", spec.contains("pjm.cabinet") && spec.contains("pjm.html"))
    }
}
