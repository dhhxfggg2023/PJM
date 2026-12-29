package com.dhhxfggg.pjm

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** 在真实 PowerShell 5.1 中执行 Get-PjmUpdateDecision 纯函数，验证独立版本与防降级规则。 */
class PcLinkIndependentVersionDecisionTest {
    @Test
    fun decisionBlocksLegacyGithubTagAndAllowsNewerLinkRelease() {
        val psFile = File("../tools/pc-link/PJM-Link.ps1").canonicalFile
        val full = psFile.readText(Charsets.UTF_8)
        val cmpStart = full.indexOf("function ConvertTo-PjmVersionParts")
        val cmpEnd = full.indexOf("function Test-PjmVersionTag")
        require(cmpStart >= 0 && cmpEnd > cmpStart)
        val block = full.substring(cmpStart, cmpEnd)
        val runner = File.createTempFile("pjm-dec-test-", ".ps1")
        try {
            runner.writeText(
                "\uFEFF" + block + "\n" +
                    "\$a = (Get-PjmUpdateDecision -RemoteTag 'v2.3.6' -LocalVersion '1.1.0' -LocalBuild 40 -RemoteLinkVersion '2.3.6' -RemoteBuild 36).Status\n" +
                    "\$b = (Get-PjmUpdateDecision -RemoteTag 'v2.3.7' -LocalVersion '1.1.0' -LocalBuild 40 -RemoteLinkVersion '1.1.0' -RemoteBuild 40).Status\n" +
                    "\$c = (Get-PjmUpdateDecision -RemoteTag 'v2.3.8' -LocalVersion '1.1.0' -LocalBuild 40 -RemoteLinkVersion '1.2.0' -RemoteBuild 41).Status\n" +
                    "\$d = (Get-PjmUpdateDecision -RemoteTag 'v2.3.8' -LocalVersion '1.2.0' -LocalBuild 41 -RemoteLinkVersion '1.1.0' -RemoteBuild 40).Status\n" +
                    "Write-Output (\$a + ',' + \$b + ',' + \$c + ',' + \$d)\n",
                Charsets.UTF_8,
            )
            val p =
                ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", runner.absolutePath)
                    .redirectErrorStream(true)
                    .start()
            val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
            p.waitFor(30, TimeUnit.SECONDS)
            assertEquals("upToDate,upToDate,updateAvailable,upToDate", out.trim())
        } finally {
            runner.delete()
        }
    }
}
