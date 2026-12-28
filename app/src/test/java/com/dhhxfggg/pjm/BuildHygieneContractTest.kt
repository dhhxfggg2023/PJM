package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S16 构建卫生契约：Wrapper 完整性校验、配置缓存友好写法、版本目录无死条目、Lint 基线。
 */
class BuildHygieneContractTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("repo root not found")
    }

    private val appBuild: String by lazy { File(rootDir, "app/build.gradle.kts").readText(Charsets.UTF_8) }

    @Test
    fun wrapperPinsDistributionSha256() {
        val props = File(rootDir, "gradle/wrapper/gradle-wrapper.properties").readText(Charsets.UTF_8)
        assertTrue("Wrapper 必须声明 distributionSha256Sum 防篡改", props.contains("distributionSha256Sum="))
        val sum =
            props
                .lineSequence()
                .first { it.trim().startsWith("distributionSha256Sum=") }
                .substringAfter("=")
                .trim()
        assertTrue("SHA-256 必须是 64 位十六进制：$sum", Regex("^[0-9a-f]{64}$").matches(sum))
    }

    @Test
    fun taskGraphSigningGateDoesNotReadTaskProjectAtConfigurationTime() {
        val gateStart = appBuild.indexOf("gradle.taskGraph.whenReady")
        assertTrue("找不到签名门禁 taskGraph 块", gateStart >= 0)
        val gate = appBuild.substring(gateStart).substringBefore("\n}\n") + "\n}"
        assertFalse("配置缓存禁止在 taskGraph.whenReady 里访问 task.project", gate.contains("task.project"))
    }

    @Test
    fun jacocoReportDoesNotCaptureCheckModePropertyAtConfigurationTime() {
        val start = appBuild.indexOf("val jacocoTestReport")
        assertTrue(start >= 0)
        val tail = appBuild.substring(start)
        assertFalse("doLast 不得在配置缓存回放时访问 project.findProperty", tail.contains("project.findProperty(\"skipCoverageRatchet\")"))
        assertTrue("skipCoverageRatchet 必须在配置期求值为任务输入", tail.contains("skipCoverageRatchet") && (tail.contains("val skipRatchet") || tail.contains("inputs.property")))
    }

    @Test
    fun versionCatalogHasNoDeadBenchmarkOrLibraryAliases() {
        val toml = File(rootDir, "gradle/libs.versions.toml").readText(Charsets.UTF_8)
        assertFalse("死条目 androidx-benchmark-junit4 应删除", toml.contains("androidx-benchmark-junit4"))
        assertFalse("死条目 android-library 插件别名应删除", toml.contains("android-library = "))
    }

    @Test
    fun lintWarningsAreBaselined() {
        assertTrue("必须提供 lint 基线文件 app/lint-baseline.xml", File(rootDir, "app/lint-baseline.xml").isFile)
        assertTrue("build.gradle.kts 必须挂接 baseline 文件", appBuild.contains("baseline = file(\"lint-baseline.xml\")"))
    }
}
