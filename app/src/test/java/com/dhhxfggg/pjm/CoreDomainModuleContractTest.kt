package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.ai.RequestBudget
import com.dhhxfggg.pjm.domain.ai.SearchTokens
import com.dhhxfggg.pjm.domain.ai.mood.MoodParser
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchProtocol
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * O17 轻量多模块契约守卫：`:core:domain` 是纯 Kotlin/JVM 模块，不依赖 Android SDK / Compose，
 * `:app` 依赖它并移除重复的源码副本；被迁移的纯逻辑类必须真正从 `:core:domain` 的产物加载。
 */
class CoreDomainModuleContractTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("cannot locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun coreDomainIsDeclaredAsPureKotlinJvmModuleAndWiredIntoApp() {
        val settings = File(rootDir, "settings.gradle.kts").readText(Charsets.UTF_8)
        assertTrue("settings.gradle.kts must include :core:domain", settings.contains("\":core:domain\""))

        val moduleBuild = File(rootDir, "core/domain/build.gradle.kts")
        assertTrue("core/domain/build.gradle.kts must exist", moduleBuild.isFile)
        val moduleScript = moduleBuild.readText(Charsets.UTF_8)
        assertTrue("core:domain must apply kotlin-jvm plugin", moduleScript.contains("kotlin") && moduleScript.contains("jvm"))
        assertFalse("core:domain must NOT use Android library plugin", moduleScript.contains("com.android.library") || moduleScript.contains("android.application"))

        val appBuild = File(rootDir, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(":app must depend on project(\":core:domain\")", appBuild.contains("project(\":core:domain\")"))
    }

    @Test
    fun migratedFilesLiveInCoreDomainAndContainNoAndroidImports() {
        val relativeTargets =
            listOf(
                "com/dhhxfggg/pjm/domain/ai/ContextManager.kt",
                "com/dhhxfggg/pjm/domain/ai/RequestBudget.kt",
                "com/dhhxfggg/pjm/domain/ai/SearchTokens.kt",
                "com/dhhxfggg/pjm/domain/ai/ToolEnvelope.kt",
                "com/dhhxfggg/pjm/domain/ai/AiMessage.kt",
                "com/dhhxfggg/pjm/domain/ai/mood/MoodState.kt",
                "com/dhhxfggg/pjm/domain/ai/search/CustomSearchConfig.kt",
            )
        for (rel in relativeTargets) {
            val inCore = File(rootDir, "core/domain/src/main/kotlin/$rel")
            assertTrue("expected migrated source in :core:domain: $rel", inCore.isFile)
            val inApp = File(rootDir, "app/src/main/java/$rel")
            assertFalse(":app must not keep duplicate copy of migrated file: $rel", inApp.isFile)
        }
        // AiEnvelope types moved out of AiMessage.kt, AiMessage moved out of AiEngine.kt
        assertFalse(File(rootDir, "app/src/main/java/com/dhhxfggg/pjm/domain/ai/AiMessage.kt").exists())

        val coreSrc = File(rootDir, "core/domain/src/main/kotlin")
        val ktFiles = coreSrc.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("expected non-empty core:domain sources", ktFiles.size >= relativeTargets.size)
        for (f in ktFiles) {
            val text = f.readText(Charsets.UTF_8)
            for (line in text.lineSequence()) {
                if (!line.trimStart().startsWith("import ")) continue
                assertFalse("${f.name} must not import Android/Compose: $line", Regex("^import (android\\.|androidx\\.|com\\.dhhxfggg\\.pjm\\.ui\\.)").containsMatchIn(line.trim()))
            }
        }
    }

    @Test
    fun migratedClassesAreLoadedFromCoreDomainArtifactAndBehaveCorrectly() {
        val classes = listOf(ContextManager::class.java, RequestBudget::class.java, SearchTokens::class.java, MoodParser::class.java, CustomSearchProtocol::class.java)
        for (cls in classes) {
            val loc =
                cls.protectionDomain
                    ?.codeSource
                    ?.location
                    ?.toURI()
                    ?.path
                    ?.replace('\\', '/') ?: ""
            assertTrue("${cls.simpleName} must be loaded from :core:domain artifact, was $loc", loc.contains("/core/domain/"))
        }
        assertTrue(SearchTokens.of("你好世界 hello").contains("世界"))
        assertTrue(ContextManager.estimateTokens("中文测试") >= 4)
        assertTrue(MoodParser.parse("MOOD: 开心\nTONE: 轻松\nCONFIDENCE: 0.9", 1000L) != null)
        assertFalse(CustomSearchProtocol.renderUrl("https://a.example?q={{query}}", "a b", 5, "k").contains("a b"))
    }
}
