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
        assertTrue("必须声明本地构建号 ToolBuild 以区分同一 tag 下的增强构建", script.contains("$" + "script:ToolBuild = 35"))
        val cmp = script.substringAfter("function Compare-PjmVersion").substringBefore("`n}")
        assertTrue("必须提供纯函数 Compare-PjmVersion 按数值比较版本段", script.contains("function Compare-PjmVersion"))
        assertTrue(cmp.contains("[int]"))
        // 决策逻辑：只有远端版本严格大于本地（Compare-PjmVersion -eq 1）才判定可更新
        val decide = script.substringAfter("function Get-PjmUpdateDecision").substringBefore("`n}")
        assertTrue("必须有纯决策函数 Get-PjmUpdateDecision 防止同 tag 覆盖本地增强版", decide.isNotEmpty())
        assertTrue("同 tag 时只有当远端包明确证明更高构建号才可更新，否则返回已最新", decide.contains("ToolBuild") || decide.contains("remoteBuild"))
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
    fun buildScriptSyncsToolVersionFromAppVersionName() {
        val build = File("../tools/pc-link/build.ps1").readText(Charsets.UTF_8)
        assertTrue("打包 zip 时必须从 app/build.gradle.kts 读取 versionName 写入包内脚本 ToolVersion，避免发新版后工具版本号滞留旧值", build.contains("versionName") && build.contains("ToolVersion"))
        assertTrue("写包内临时脚本必须带 UTF-8 BOM", build.contains("UTF8Encoding"))
    }
}
