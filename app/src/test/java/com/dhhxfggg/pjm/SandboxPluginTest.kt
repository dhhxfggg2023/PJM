package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 插件 manifest 的自洽性校验。
 *
 * 这些规则决定「安装时用户看到的是不是真的」：
 * 声明了却取不到的凭据是误导，通配符是把审批变成一句废话。
 */
class SandboxPluginTest {
    private fun plugin(
        allow: List<String> = listOf("api.example.com"),
        creds: List<String> = emptyList(),
        script: String = "function run(i) { return 'ok'; }",
    ) = SandboxPlugin(
        id = "test",
        name = "测试插件",
        description = "用于测试",
        allowHosts = allow,
        credentialHosts = creds,
        script = script,
    )

    @Test
    fun validManifestHasNoProblems() {
        assertTrue(plugin().validate().isEmpty())
    }

    @Test
    fun missingFieldsAreReported() {
        val problems =
            SandboxPlugin(
                id = "",
                name = "",
                description = "",
                script = "",
            ).validate()
        assertTrue("应报缺 id", problems.any { it.contains("id") })
        assertTrue("应报缺 name", problems.any { it.contains("name") })
        assertTrue("应报缺脚本", problems.any { it.contains("脚本") })
    }

    /** 通配符会把审批变成一句废话：用户看到一行字，实际开放的是整片域。 */
    @Test
    fun wildcardHostIsRejected() {
        val problems = plugin(allow = listOf("*.example.com")).validate()
        assertTrue("通配符必须被拒，实际 " + problems, problems.any { it.contains("通配符") })
    }

    /** 声明了却永远取不到的凭据是误导，安装时就该拦下。 */
    @Test
    fun credentialHostOutsideAllowListIsRejected() {
        val problems =
            plugin(
                allow = listOf("api.example.com"),
                creds = listOf("other.example.com"),
            ).validate()
        assertTrue("越界凭据必须被拒，实际 " + problems, problems.any { it.contains("other.example.com") })
    }

    @Test
    fun credentialHostInsideAllowListIsFine() {
        val problems =
            plugin(
                allow = listOf("api.example.com"),
                creds = listOf("api.example.com"),
            ).validate()
        assertTrue("problems=" + problems, problems.isEmpty())
    }

    @Test
    fun hostsAreNormalized() {
        val p = plugin(allow = listOf("API.Example.COM"), creds = listOf("  api.example.com  "))
        assertEquals(setOf("api.example.com"), p.normalizedAllowHosts())
        assertEquals(setOf("api.example.com"), p.normalizedCredentialHosts())
        assertTrue("归一化后应通过校验", p.validate().isEmpty())
    }
}
