package com.dhhxfggg.pjm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * O15 仓库级构建脚本治理守卫：
 * - 根 `gradlew.bat` 的 CLASSPATH 必须指向 wrapper jar（此前被改成空字符串导致 wrapper 必失败）；
 * - 权威构建脚本固化在 `tools/scripts/` 并**纳入 Git 跟踪**，且不含写死的本机盘符绝对路径（换机可用）；
 * - `app/build/` 下的入口保留可运行的转发副本，`tools/pjm-build/` 保留自愈恢复能力。
 */
class BuildScriptsGovernanceTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("cannot locate repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun rootGradlewBatHasNonEmptyWrapperClasspath() {
        val f = File(rootDir, "gradlew.bat")
        assertTrue("gradlew.bat must exist", f.isFile)
        val text = f.readText(Charsets.UTF_8)
        assertFalse("gradlew.bat must not overwrite CLASSPATH with an empty string", Regex("(?m)^set CLASSPATH=\\s*$").containsMatchIn(text))
        assertTrue(
            "gradlew.bat must set CLASSPATH to gradle-wrapper.jar",
            text.contains("set CLASSPATH=%APP_HOME%\\gradle\\wrapper\\gradle-wrapper.jar") || text.contains("set CLASSPATH=%APP_HOME%/gradle/wrapper/gradle-wrapper.jar"),
        )
        assertTrue("wrapper jar must exist", File(rootDir, "gradle/wrapper/gradle-wrapper.jar").isFile)
    }

    @Test
    fun authoritativeScriptsAreTrackedAndFreeOfHardcodedDriveLetters() {
        val required = listOf("g.bat", "gate4.bat", "adb.bat", "adb5554.ps1", "gate-device.bat", "restore.bat")
        for (name in required) {
            val rel = "tools/scripts/$name"
            val f = File(rootDir, rel)
            assertTrue("authoritative script missing: $rel", f.isFile)
            val text = f.readText(Charsets.UTF_8)
            assertFalse("$rel must not hardcode D:\\ drive paths (use env vars / local.properties)", text.contains("D:\\") || text.contains("D:/"))
            val tracked = runGit("ls-files", "--error-unmatch", rel)
            assertEquals("$rel must be tracked by git: ${tracked.second}", 0, tracked.first)
        }
    }

    @Test
    fun appBuildForwardsWorkAndSelfHealSourceIsToolsScripts() {
        // g.bat is callable from anywhere and delegates to tools/scripts/g.bat
        val gb = File(rootDir, "app/build/g.bat")
        assertTrue(gb.isFile)
        val gbText = gb.readText(Charsets.UTF_8)
        assertTrue("app/build/g.bat must point to tools\\scripts", gbText.contains("tools") && gbText.contains("scripts"))

        val process =
            ProcessBuilder("cmd", "/c", gb.absolutePath, "--version")
                .directory(rootDir)
                .redirectErrorStream(true)
                .start()
        val out = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
        assertTrue("g.bat --version did not finish in 120s", process.waitFor(120, TimeUnit.SECONDS))
        assertEquals("g.bat --version failed:\n" + out.takeLast(1500), 0, process.exitValue())
        assertTrue("expected Gradle 9.9.4 version banner, got:\n" + out.takeLast(1000), out.contains("Gradle 9.9.4"))
    }

    private fun runGit(vararg args: String): Pair<Int, String> {
        val pb = ProcessBuilder(listOf("git") + args.toList()).directory(rootDir).redirectErrorStream(true).start()
        val text = pb.inputStream.bufferedReader(Charsets.UTF_8).readText()
        pb.waitFor(30, TimeUnit.SECONDS)
        return pb.exitValue() to text.trim()
    }
}
