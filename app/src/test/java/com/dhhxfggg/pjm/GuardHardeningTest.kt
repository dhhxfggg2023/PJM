package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S15 守卫加固契约：白名单按相对路径、别名/全限定名绕过封堵、编码扫描范围、
 * 令牌定义文件排除、core:domain 纳入架构扫描与 verify.bat 的 core ktlint 检查。
 */
class GuardHardeningTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("repo root not found")
    }

    private fun guard(name: String): String = File(rootDir, "build-logic/src/main/java/com/dhhxfggg/pjm/buildlogic/$name").readText(Charsets.UTF_8)

    @Test
    fun unifiedComponentWhitelistIsRelativePathAndBlocksAliasAndFullyQualified() {
        val src = guard("UnifiedComponentGuard.java")
        assertTrue("白名单必须按相对路径匹配", src.contains("ui/component/PjmButtons.kt") && src.contains("ui/screen/SettingsComponents.kt"))
        assertFalse("不得再按文件名豁免（任意目录同名文件都能绕过）", src.contains("ALLOWED_FILES"))
        assertTrue("必须识别 import 别名绕过（as ...）", src.contains(" as "))
        assertTrue("必须识别全限定名调用绕过", src.contains("全限定"))
    }

    @Test
    fun sourceEncodingScansTestsCoreAndBuildLogic() {
        val plugin = guard("PjmGuardsPlugin.java")
        for (needle in listOf("src/test", "src/androidTest", "core/domain/src", "build-logic/src")) {
            assertTrue("编码守卫必须扫描 $needle", plugin.contains(needle))
        }
        val src = guard("SourceEncodingGuard.java")
        assertTrue("编码守卫必须支持多扫描根", src.contains("ConfigurableFileCollection"))
        assertTrue("编码守卫必须扫描 java 文件（build-logic 守卫自身）", src.contains("\"java\""))
    }

    @Test
    fun architectureGuardCoversCoreDomain() {
        val plugin = guard("PjmGuardsPlugin.java")
        assertTrue("架构守卫必须把 core/domain 纳入扫描", plugin.contains("core/domain/src/main/kotlin"))
    }

    @Test
    fun designTokenGuardExcludesTokenDefinitions() {
        val src = guard("DesignTokenGuard.java")
        assertTrue("令牌定义文件必须从裸 dp 账单中排除", src.contains("theme/PjmSpacing.kt"))
        assertTrue("排除列表必须是相对路径匹配", src.contains("TOKEN_DEFINITION_FILES"))
    }

    @Test
    fun verifyBatRunsCoreDomainKtlint() {
        val verify = File(rootDir, "tools/verify.bat").readText(Charsets.UTF_8)
        assertTrue("verify.bat 必须包含 :core:domain:ktlintCheck", verify.contains(":core:domain:ktlintCheck"))
    }
}
