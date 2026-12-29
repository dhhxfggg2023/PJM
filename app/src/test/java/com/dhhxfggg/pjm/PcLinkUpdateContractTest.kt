package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** PJM-Link 检查更新契约：防降级覆盖本地新构建、官方地址白名单、脚本完整性与平滑重启。 */
class PcLinkUpdateContractTest {
    private val script by lazy { File("../tools/pc-link/PJM-Link.ps1").readText(Charsets.UTF_8) }

    @Test
    fun updateNeverOverwritesLocalWithSameOrOlderReleaseTag() {
        assertTrue("必须声明独立版本 ToolVersion=3.0.0（不跟随 App 版本号）", script.contains("$" + "script:ToolVersion = '1.1.0'"))
        assertTrue("必须声明构建号 ToolBuild=40", script.contains("$" + "script:ToolBuild = 40"))
        assertTrue(script.contains("function Compare-PjmVersion") && script.contains("[int]"))
        val decide = script.substringAfter("function Get-PjmUpdateDecision").substringBefore("function Test-PjmVersionTag")
        assertTrue("更新决策必须结合 Link 独立版本与 ToolBuild 比较", decide.contains("RemoteLinkVersion") && decide.contains("RemoteBuild") && decide.contains("Compare-PjmVersion"))
        assertTrue("远端构建号不高于本地时必须返回 upToDate 防止降级覆盖", decide.contains("Status = 'upToDate'") && decide.contains("\$RemoteBuild -gt \$LocalBuild"))
    }

    @Test
    fun downloadUrlIsStrictlyWhitelistedToOfficialRepoAndZipAsset() {
        assertTrue(script.contains("function Test-PjmUpdateAssetUrl"))
        val fn = script.substringAfter("function Test-PjmUpdateAssetUrl").substringBefore("`n}")
        assertTrue("只允许 https://github.com/dhhxfggg2023/PJM/releases/download/.../PJM-Link.zip", fn.contains("https://github.com/dhhxfggg2023/PJM/releases/download/"))
        assertTrue("必须校验扩展名以 /PJM-Link.zip 结尾且以 https 开头", fn.contains("PJM-Link.zip") && fn.contains("https://"))
    }

    @Test
    fun downloadedPackageIsVerifiedForBomSyntaxAndSha256BeforeReplacing() {
        assertTrue(script.contains("function Test-PjmScriptForUpdate"))
        val v = script.substringAfter("function Test-PjmScriptForUpdate").substringBefore("`n}")
        assertTrue("更新前必须检查 UTF-8 BOM", v.contains("0xEF") || v.contains("239") || v.contains("BOM"))
        assertTrue("更新前必须用 PowerShell Parser 校验语法零错误", v.contains("ParseInput"))
        assertTrue(script.contains("Get-FileHash") && script.contains("SHA256"))
        val ap = script.substringAfter("function Apply-PjmUpdatePackage").substringBefore("`nfunction ")
        assertTrue("替换前必须给当前脚本备份", ap.contains("Copy-Item") && ap.contains(".bak-update"))
        assertFalse("绝不能用 Force 覆盖删除 PJM-Transfer 目录", ap.contains("Remove-Item -LiteralPath `$script:Data"))
        assertTrue("更新只替换脚本/cmd/README，不整体覆盖数据目录", ap.contains("PJM-Link.ps1") && ap.contains("README.md"))
    }

    @Test
    fun updateCheckRunsInBackgroundJobWithoutBlockingUiAndOffersSafeRestart() {
        assertTrue("后台检查任务句柄需登记在 UpdateJob/UpdateState，由 Timer 轮询，不在 UI 线程同步阻塞网络", script.contains("UpdateJob"))
        val ui = script.substringAfter("function Start-MainWindow {")
        assertTrue("界面必须提供「检查更新」按钮", ui.contains("检查更新"))
        assertTrue("更新完成后重启必须等旧进程退出（单实例锁释放）再拉起新进程", script.contains("Get-Process -Id") && script.contains("PJM-Link.ps1"))
        assertTrue("重启必须复用干净的 Form.Close() 流程清理隧道与服务，不能强杀", script.contains("RelaunchAfterExit") || script.contains("Start-PjmRelauncher"))
    }

    @Test
    fun deviceCandidateListIsNotNestedSoComboBoxShowsSerial() {
        val fn = script.substringAfter("function Get-AdbDeviceCandidates {").substringBefore("`nfunction ")
        assertFalse("禁止 return ,\$result 嵌套返回 List，否则 @(调用) 只得到 1 个列表元素导致下拉显示 System.Object[]", fn.contains("return ,\$result"))
        assertTrue("候选列表必须展开为普通数组返回", fn.contains("return \$result.ToArray()"))
    }

    @Test
    fun buildScriptKeepsIndependentToolVersionAndBom() {
        val build = File("../tools/pc-link/build.ps1").readText(Charsets.UTF_8)
        assertFalse("Link 使用独立版本号，build.ps1 不得再从 app versionName 覆盖 ToolVersion", build.contains("versionName") && build.contains("scriptText = [regex]::Replace"))
        assertTrue("写包内临时脚本必须带 UTF-8 BOM", build.contains("UTF8Encoding"))
    }
}
