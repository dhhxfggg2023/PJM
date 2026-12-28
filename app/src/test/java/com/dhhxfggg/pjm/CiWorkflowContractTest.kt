package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S13 契约：windows-latest 零签名 CI 工作流。
 *
 * 仓库不带任何签名密钥材料；CI 只跑不需要正式证书的阶段（编译、守卫、Debug/Release 单测），
 * 不能运行 assembleRelease 这类会被签名门禁拦截的打包任务，也不得把 keystore 密码写进明文。
 */
class CiWorkflowContractTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("repo root not found")
    }

    private val workflowDir = File(rootDir, ".github/workflows")

    @Test
    fun workflowRunsOnWindowsLatestWithoutReleaseSigning() {
        assertTrue(".github/workflows 目录必须存在", workflowDir.isDirectory)
        val files = workflowDir.listFiles { f -> f.isFile && (f.extension == "yml" || f.extension == "yaml") }
        assertTrue("至少需要一个 GitHub Actions 工作流", !files.isNullOrEmpty())
        val text = files!!.joinToString("\n---\n") { it.readText(Charsets.UTF_8) }
        assertTrue("CI 必须运行在 windows-latest", text.contains("windows-latest"))
        assertFalse("零签名 CI 不得运行 assembleRelease", Regex("(?m)^\\s*(run:|args:).*assembleRelease").containsMatchIn(text))
        assertFalse("零签名 CI 不得运行 gate4.bat（其含 X_RELEASE_R8）", text.contains("gate4.bat"))
        assertFalse("工作流不得包含明文 keystore 密码", text.contains("storePassword=") || text.contains("keyPassword="))
        assertTrue("CI 必须执行 guarded compile", text.contains(":app:compileDebugKotlin"))
        assertTrue("CI 必须执行 Debug 单测", text.contains(":app:testDebugUnitTest"))
        assertTrue("CI 必须执行 ktlint", text.contains("ktlintCheck"))
    }

    @Test
    fun gitignoreAllowsWorkflowDirectoryButKeepsSigningHidden() {
        val ignore = File(rootDir, ".gitignore").readText(Charsets.UTF_8)
        assertTrue(".gitignore 必须放行 .github/workflows/*.yml", ignore.contains("!.github/workflows/*.yml"))
        assertTrue(".gitignore 仍必须忽略 keystore.properties", ignore.contains("keystore.properties"))
    }
}
