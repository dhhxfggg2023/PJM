package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S17 覆盖率治理契约：Room 生成的 *_Impl 不计入分母、总覆盖率基线提高到 14%、
 * domain 分组基线补齐新增分组并收紧。
 */
class CoverageRatchetContractTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir
    }

    private val appBuild: String by lazy { File(rootDir, "app/build.gradle.kts").readText(Charsets.UTF_8) }

    private val domainBaseline: Map<String, Double> by lazy {
        File(rootDir, "app/coverage-domain-baseline.txt")
            .readText(Charsets.UTF_8)
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .filter { it.contains('=') }
            .associate { line ->
                val (name, value) = line.split("=", limit = 2)
                name to value.toDouble()
            }
    }

    @Test
    fun roomGeneratedDaosAreExcludedFromCoverage() {
        val start = appBuild.indexOf("classDirectories.setFrom(")
        assertTrue("找不到 classDirectories 配置", start >= 0)
        val block = appBuild.substring(start).substringBefore("sourceDirectories.setFrom(")
        assertTrue("必须排除 Room 生成的 *_Impl.class（无执行行数却占分母）", block.contains("**/data/db/*_Impl.class"))
    }

    @Test
    fun totalLineCoverageFloorIsReadFromBaseline() {
        assertTrue("总行覆盖率底线必须达到 0.14", (domainBaseline["total"] ?: 0.0) >= 0.14)
        assertTrue("build.gradle.kts 必须从 coverage-domain-baseline.txt 读取 total 底线", appBuild.contains("startsWith(\"total=\")"))
        assertFalse("不得保留硬编码的 0.14 底线", Regex("ratio >= 0\\.14\\b").containsMatchIn(appBuild))
        assertFalse("不得保留旧的 0.11 底线", Regex("ratio >= 0\\.11\\b").containsMatchIn(appBuild))
    }

    @Test
    fun domainBaselineIncludesBackupAndIsTightened() {
        assertTrue("基线必须包含新增的 backup 分组，否则报告校验会失败", domainBaseline.containsKey("backup"))
        assertTrue("ai 分组基线应至少提高到 30.14", (domainBaseline["ai"] ?: 0.0) >= 30.14)
        assertTrue("net 分组基线应至少提高到 93.39", (domainBaseline["net"] ?: 0.0) >= 93.39)
        assertTrue("util 分组基线应至少提高到 18.10（实测 18.17）", (domainBaseline["util"] ?: 0.0) >= 18.10)
    }
}
