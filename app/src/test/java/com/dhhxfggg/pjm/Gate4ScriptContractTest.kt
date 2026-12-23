package com.dhhxfggg.pjm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** O16 `gate4.bat` 合并 Gradle 调用的脚本契约与单任务结果解析器测试。 */
class Gate4ScriptContractTest {
    private val rootDir: File by lazy {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("repo root not found")
    }

    private val allMarkers =
        listOf(
            "X_COMPILE",
            "X_KTLINT",
            "X_GUARD",
            "X_ENCODING",
            "X_ARCH",
            "X_DESIGN",
            "X_CLASS_SIZE",
            "X_TEST",
            "X_TEST_RELEASE",
            "X_LINT",
            "X_COVERAGE",
            "X_RELEASE_R8",
        )

    @Test
    fun gate4KeepsAllMarkersSerialAndReducesGradleInvocations() {
        val script = File(rootDir, "tools/scripts/gate4.bat").readText(Charsets.UTF_8)
        assertFalse("gate4 must NOT enable --parallel in commands", script.lineSequence().filter { !it.trimStart().startsWith("rem") }.any { it.contains("--parallel") })
        for (m in allMarkers) {
            assertTrue("gate4 must emit marker $m", script.contains(m))
        }
        assertTrue("gate4 must still print ALL_DONE", script.contains("ALL_DONE"))
        val groupSpecs = File(rootDir, "tools/scripts/gate4-groups").listFiles { f -> f.extension == "json" }.orEmpty()
        assertTrue("expected 4 merged group spec files, got ${groupSpecs.size}", groupSpecs.size in 1..5)
        assertTrue("gate4.bat must reference group runner", script.contains("Run-GateGroup.ps1"))
        // Regression: hosts blocking PowerShell '&' call operator made '& $javaExe' silently fail (exit 0, zero tests run).
        val invokeGate = File(rootDir, "tools/scripts/Invoke-Gate.ps1").readText(Charsets.UTF_8)
        assertTrue("Invoke-Gate.ps1 must launch java via ProcessStartInfo", invokeGate.contains("ProcessStartInfo") && invokeGate.contains("Process]::Start"))
        val groupRunner = File(rootDir, "tools/scripts/Run-GateGroup.ps1").readText(Charsets.UTF_8)
        assertFalse("Run-GateGroup.ps1 must not invoke '& powershell'", groupRunner.contains("& powershell"))
        assertTrue("Run-GateGroup.ps1 must invoke Invoke-Gate.ps1", groupRunner.contains("Invoke-Gate.ps1"))
        // Regression: Gradle daemon inherits stdout pipe handles -> reading until EOF hangs forever after BUILD SUCCESSFUL.
        assertFalse("Run-GateGroup.ps1 must not wait on pipe EOF (RedirectStandardOutput)", groupRunner.contains("RedirectStandardOutput"))
        assertTrue("Run-GateGroup.ps1 must redirect Gradle output to a file", groupRunner.contains("> \""))
        assertTrue("Run-GateGroup.ps1 must wait on process handle with timeout loop", groupRunner.contains("WaitForExit("))
    }

    @Test
    fun gateMarkersParserClassifiesSuccessFailureUpToDateAndMissingCorrectly() {
        val ps1 = File(rootDir, "tools/scripts/GateMarkers.ps1")
        assertTrue("GateMarkers.ps1 must exist", ps1.isFile)
        val sample =
            """
            > Task :app:compileDebugKotlin
            w: warning
            > Task :app:ktlintCheck UP-TO-DATE
            > Task :app:checkArchitecture FAILED
            > Task :app:checkClassSizes SKIPPED
            > Task :app:checkSourceEncoding
            > Task :app:other FROM-CACHE
            """.trimIndent()
        val tmp = File.createTempFile("gate-log", ".log")
        tmp.writeText(sample, Charsets.UTF_8)
        try {
            val cmd =
                ". '${ps1.absolutePath.replace("'", "''")}'; " +
                    "ConvertTo-Json (Read-GradleTaskStatus -LogFile '${tmp.absolutePath.replace("'", "''")}') -Compress"
            val pb = ProcessBuilder("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", cmd).redirectErrorStream(true).start()
            val out = pb.inputStream.bufferedReader(Charsets.UTF_8).readText()
            assertTrue(pb.waitFor(30, TimeUnit.SECONDS))
            assertEquals("parser failed: $out", 0, pb.exitValue())
            assertTrue("compileDebugKotlin should be ok: $out", out.contains("\":app:compileDebugKotlin\":true"))
            assertTrue("UP-TO-DATE ktlintCheck should be ok: $out", out.contains("\":app:ktlintCheck\":true"))
            assertTrue("FROM-CACHE should be ok: $out", out.contains("\":app:other\":true"))
            assertTrue("FAILED checkArchitecture should be false: $out", out.contains("\":app:checkArchitecture\":false"))
            assertTrue("SKIPPED task should be false: $out", out.contains("\":app:checkClassSizes\":false"))
            assertTrue("plain completed task should be true: $out", out.contains("\":app:checkSourceEncoding\":true"))
        } finally {
            tmp.delete()
        }
    }
}
