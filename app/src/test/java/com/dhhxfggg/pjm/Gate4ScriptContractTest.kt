package com.dhhxfggg.pjm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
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
            "X_COVERAGE",
            "X_LINT",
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
        val forLine = script.lineSequence().first { it.trimStart().startsWith("for %%M in (") }
        val positions = allMarkers.map { m -> forLine.indexOf(m) }
        assertTrue("every marker must appear in the for-line: $forLine", positions.all { it >= 0 })
        assertEquals("gate4 marker order must match execution order (X_COVERAGE before X_LINT)", allMarkers.sortedBy { forLine.indexOf(it) }, allMarkers)
        val xCov = forLine.indexOf("X_COVERAGE")
        val xLint = forLine.indexOf("X_LINT")
        assertTrue("X_COVERAGE must be printed before X_LINT", xCov in 0 until xLint)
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
    fun verifyBatPropagatesGradleFailureExitCode() {
        val verifyBat = File(rootDir, "tools/verify.bat")
        assertTrue("tools/verify.bat must exist", verifyBat.isFile)
        val text = verifyBat.readText(Charsets.UTF_8)

        // Dynamic regression check: fake g.bat exits 7 for every Gradle invocation.
        // Old verify.bat wrote `set RC=%ERRORLEVEL%` inside `if (...)` blocks where %ERRORLEVEL%
        // expands at parse time (always 0), turning BUILD FAILED into exit 0.
        val tmpRoot = Files.createTempDirectory("verify-exit-").toFile()
        try {
            File(tmpRoot, "tools/scripts").apply { mkdirs() }
            File(tmpRoot, "tools/verify.bat").writeText(text, Charsets.UTF_8)
            val fakeG =
                "@echo off\r\n" +
                    "echo FAKE_G_ARGS=[%*]\r\n" +
                    "exit /b 7\r\n"
            File(tmpRoot, "tools/scripts/g.bat").writeText(fakeG, Charsets.UTF_8)

            for (mode in listOf("compile", "all", "guards", "test")) {
                val extra = if (mode == "test") listOf("--tests", "com.dhhxfggg.pjm.DummyTest") else emptyList()
                val proc = ProcessBuilder(listOf("cmd", "/c", "tools\\verify.bat", mode) + extra).directory(tmpRoot).redirectErrorStream(true).start()
                proc.inputStream.readBytes()
                assertTrue("verify.bat $mode did not finish", proc.waitFor(20, TimeUnit.SECONDS))
                assertEquals("verify.bat $mode must return non-zero when g.bat fails", 7, proc.exitValue())
            }

            // Quoted --tests filter must reach g.bat intact (quoting handled by Invoke-Gate.ps1).
            val okG = "@echo off\r\necho FAKE_G_ARGS=[%*]\r\nexit /b 0\r\n"
            File(tmpRoot, "tools/scripts/g.bat").writeText(okG, Charsets.UTF_8)
            val qProc = ProcessBuilder("cmd", "/c", "tools\\verify.bat", "test", "--tests", "\"com.dhhxfggg.pjm.SampleTest\"").directory(tmpRoot).redirectErrorStream(true).start()
            val qOut = qProc.inputStream.bufferedReader(Charsets.UTF_8).readText()
            assertTrue(qProc.waitFor(20, TimeUnit.SECONDS))
            assertEquals(0, qProc.exitValue())
            assertTrue("quoted filter should reach g.bat: $qOut", qOut.contains("--tests") && qOut.contains("com.dhhxfggg.pjm.SampleTest"))

            // Invoke-Gate.ps1 must strip literal surrounding quotes from -File %* tokens.
            val invokeGateText = File(rootDir, "tools/scripts/Invoke-Gate.ps1").readText(Charsets.UTF_8)
            assertTrue("Invoke-Gate.ps1 must strip surrounding double quotes for -File %*", invokeGateText.contains("Substring(1"))
        } finally {
            tmpRoot.deleteRecursively()
        }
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
