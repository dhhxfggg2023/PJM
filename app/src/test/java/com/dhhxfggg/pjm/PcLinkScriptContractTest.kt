package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PJM-Link.ps1（电脑端工具）关键契约回归。
 * PowerShell 5.1 对无 BOM UTF-8 会按 ANSI 解码中文导致语法错误，因此脚本必须保留 BOM。
 */
class PcLinkScriptContractTest {
    private val scriptFile = File("../tools/pc-link/PJM-Link.ps1")
    private val script by lazy { scriptFile.readText(Charsets.UTF_8) }

    @Test
    fun pcLinkScriptKeepsUtf8BomForWindowsPowerShell51() {
        val head = scriptFile.readBytes().take(3)
        assertTrue("PJM-Link.ps1 必须带 UTF-8 BOM (EF BB BF)，否则 PowerShell 5.1 中文乱码无法启动", head == listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
    }

    @Test
    fun selectAdbDeviceNeverAutoConnectsEmulatorOrMumu() {
        val start = script.indexOf("function Test-IsEmulatorSerial")
        val end = script.indexOf("function Start-Pull", start)
        assertTrue("必须存在设备候选与选择函数", start >= 0 && end > start)
        val block = script.substring(start, end)
        assertTrue("模拟器 emulator- 与 127.0.0.1 回环设备必须被识别为非真机", block.contains("emulator-") && block.contains("127.0.0.1"))
        assertTrue("设备选择必须支持用户手动指定 PreferredSerial", block.contains("PreferredSerial"))
        assertTrue("后台监控线程必须把当前 serial 写回共享 State", block.contains("State.Serial"))
    }

    @Test
    fun pushedEndpointUsesReferenceListAndJsonArrayHelper() {
        val idx = script.indexOf("'/api/pc/pushed'")
        assertTrue("必须提供 /api/pc/pushed", idx >= 0)
        val block = script.substring(idx, script.indexOf("'/api/pc/pull'", idx))
        assertTrue("必须用 List[string] 收集键，避免 scriptblock 内 += 修改外层副本失效", block.contains("List[string]"))
        assertFalse("不得再用 @() + scriptblock += 收集键", block.contains("\$keys = @()"))
        assertTrue("必须走 JSON 数组序列化辅助函数，避免单元素被解包", block.contains("ConvertTo-JsonArray"))
    }

    @Test
    fun safeNamePreservesExtensionAndSkipChecksFileLength() {
        val safeStart = script.indexOf("function Get-SafeName")
        val safeBlock = script.substring(safeStart, script.indexOf("function Get-PartPath", safeStart))
        assertTrue("截断文件名时必须保留扩展名", safeBlock.contains("GetExtension"))
        val pushIdx = script.indexOf("function Receive-UploadFile")
        val pushBlock = script.substring(pushIdx, script.indexOf("function Invoke-ServerLoop", pushIdx))
        assertTrue("跳过前必须比对磁盘文件大小与本次上传大小一致", pushBlock.contains("\$knownLen -eq \$length"))
    }

    @Test
    fun closeCleanupStopsBothListenersAndChecksLivePush() {
        val idx = script.indexOf("\$form.Add_FormClosing(")
        val block = script.substring(idx, idx + 2200)
        assertTrue("退出前必须同时检查拉取与手机推送活动", block.contains("Test-PushLive"))
        assertTrue("退出清理必须先调用 Stop-TransferServices 停止监听", block.contains("Stop-TransferServices"))
        val svc = script.substring(script.indexOf("function Stop-TransferServices"), script.indexOf("function Stop-JobEntry"))
        assertTrue("Stop-TransferServices 必须停止 FastListener 解除 AcceptTcpClient 阻塞", svc.contains("FastListener"))
    }
}
