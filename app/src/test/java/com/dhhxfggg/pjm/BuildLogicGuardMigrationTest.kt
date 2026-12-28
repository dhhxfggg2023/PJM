package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S14 契约：守卫纯搬迁到 included build `build-logic/`。
 *
 * 任务路径（:app:checkArchitecture / checkClassSizes / checkUnifiedComponents /
 * checkSourceEncoding / checkDesignTokens）、12 个 X_* marker 与门禁行为不变；
 * app/build.gradle.kts 不再内联守卫类实现。
 */
class BuildLogicGuardMigrationTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("repo root not found")
    }

    @Test
    fun guardsLiveInIncludedBuildLogicModule() {
        val settings = File(rootDir, "settings.gradle.kts").readText(Charsets.UTF_8)
        assertTrue("settings.gradle.kts 必须 includeBuild(\"build-logic\")", settings.contains("includeBuild(\"build-logic\")"))
        val logicDir = File(rootDir, "build-logic")
        assertTrue("build-logic 目录必须存在", logicDir.isDirectory)
        assertTrue("build-logic/settings.gradle.kts 必须存在", File(logicDir, "settings.gradle.kts").isFile)
        assertTrue("build-logic/build.gradle.kts 必须存在", File(logicDir, "build.gradle.kts").isFile)
        val logicSources = File(logicDir, "src/main/java").walkTopDown().filter { it.isFile && it.extension == "java" }.toList()
        assertTrue("build-logic 必须包含守卫 Kotlin 源码", logicSources.size >= 5)
        val allLogic = logicSources.joinToString("\n") { it.readText(Charsets.UTF_8) }
        for (guard in listOf("UnifiedComponentGuard", "SourceEncodingGuard", "DesignTokenGuard", "ClassSizeGuard")) {
            assertTrue("build-logic 缺少守卫实现 $guard", allLogic.contains(guard))
        }
        val appBuild = File(rootDir, "app/build.gradle.kts").readText(Charsets.UTF_8)
        for (guard in listOf("class UnifiedComponentGuard", "class SourceEncodingGuard", "class DesignTokenGuard", "class ClassSizeGuard")) {
            assertFalse("app/build.gradle.kts 不得再内联 $guard", appBuild.contains(guard))
        }
        assertFalse("app/build.gradle.kts 不得再保留 checkArchitecture 内联实现", appBuild.contains("tasks.register(\"checkArchitecture\")"))
        for (task in listOf("checkArchitecture", "checkClassSizes", "checkUnifiedComponents", "checkSourceEncoding", "checkDesignTokens")) {
            assertTrue("app/build.gradle.kts 必须引用 build-logic 守卫任务 $task", appBuild.contains(task))
        }
    }
}
