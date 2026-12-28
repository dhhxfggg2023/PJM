package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S12 回归：`testReleaseUnitTest` 收缩为 release 变体敏感的契约测试子集，
 * 避免 300+ 测试类在 Debug/Release 两个变体重复跑两遍；全量单测仍由 `testDebugUnitTest` 执行。
 */
class ReleaseUnitTestSubsetContractTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("repo root not found")
    }

    private val script: String by lazy { File(rootDir, "app/build.gradle.kts").readText(Charsets.UTF_8) }

    @Test
    fun releaseUnitTestRunsOnlyReleaseSensitiveContractTests() {
        val marker = script.indexOf("testReleaseUnitTest")
        assertTrue("app/build.gradle.kts 缺少 testReleaseUnitTest 收缩配置", marker >= 0)
        val tail = script.substring(marker)
        assertTrue("release 单测必须使用 includeTestsMatching 白名单", tail.contains("includeTestsMatching"))
        assertTrue("release 单测必须显式拒绝零匹配以防过滤失效后静默全绿", tail.contains("isFailOnNoMatchingTests"))
        for (name in listOf("PjmPluginKeepRulesTest", "SandboxJniKeepRulesTest", "BackupRulesExclusionTest", "OnDemandPermissionSourceGuardTest", "Gate4ScriptContractTest")) {
            assertTrue("release 单测子集缺少 $name", tail.contains(name))
        }
        for (slowOrPureDebug in listOf("SandboxHttpTimeoutTest", "F8ViewModelTest", "IntegritySweeperTest", "ChatViewModelBusyTest")) {
            assertFalse("全量慢测/纯业务测 $slowOrPureDebug 不应在 release 子集重复执行", tail.contains(slowOrPureDebug))
        }
    }

    @Test
    fun debugUnitTestTaskIsNotFilteredOrShrunk() {
        assertFalse("debug 全量单测不得被白名单过滤", script.contains("name == \"testDebugUnitTest\""))
    }
}
