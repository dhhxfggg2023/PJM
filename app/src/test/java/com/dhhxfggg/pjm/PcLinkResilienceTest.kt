package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** PJM-Link.ps1 突发场景防护契约（双开、拔线、断点清理、并发账本、磁盘满、超长路径）。 */
class PcLinkResilienceTest {
    private val script by lazy { File("../tools/pc-link/PJM-Link.ps1").readText(Charsets.UTF_8) }

    @Test
    fun singleInstanceMutexPreventsDoubleLaunch() {
        assertTrue("必须有按数据目录区分的单实例 Mutex 防双开", script.contains("function Enter-SingleInstance") && script.contains("SingleInstance"))
        assertTrue("已有实例在跑时提示并退出，不抢端口或隧道", script.contains("已有 PJM Link 正在运行"))
    }

    @Test
    fun ledgerMapUsesConcurrentDictionaryAndLockedReads() {
        val rt = script.substring(script.indexOf("function New-Runtime"), script.indexOf("function Test-IsEmulatorSerial"))
        assertTrue("推送账本 map 必须用 ConcurrentDictionary 跨 runspace 安全读写", rt.contains("ConcurrentDictionary[string,string]"))
        assertFalse("不得再在锁外直接 ContainsKey Ledger.map", script.contains("\$Runtime.Ledger.map.ContainsKey("))
    }

    @Test
    fun tunnelsRemovedPerSerialWithoutTouchingOtherDevicesOrServers() {
        val rt = script.substring(script.indexOf("function Remove-Tunnels"), script.indexOf("function Stop-BundledAdb"))
        assertTrue("移除隧道必须显式带目标序列号参数 TargetSerial，不能依赖全局当前值", rt.contains("TargetSerial"))
        assertFalse("Remove-Tunnels 绝不执行 forward --remove-all / reverse --remove-all", rt.contains("remove-all"))
        assertTrue("切换设备前先清理旧 serial 的隧道", script.contains("Disconnect-OldSerialTunnels"))
    }

    @Test
    fun pushTempUsesDistinctSuffixAndDiskSpaceChecked() {
        assertTrue("push 临时文件与 pull 可续传 part 区分后缀", script.contains("Get-PushPartPath") || script.contains(".push.part"))
        assertTrue("接收前必须检查可用磁盘空间（移动硬盘掉线/盘满提前拒绝）", script.contains("Test-DiskSpaceEnough"))
    }

    @Test
    fun safeNameBoundsTotalPathLength() {
        val start = script.indexOf("function Get-SafeName")
        val block = script.substring(start, script.indexOf("function Get-PartPath", start))
        assertTrue("文件名长度上限收紧并保留扩展名，避免叠加目录后超 MAX_PATH", block.contains("90") || block.contains("96"))
    }

    @Test
    fun nonceCacheUsesInsertionOrderedEviction() {
        val idx = script.indexOf("function Test-PcRequestToken")
        val block = script.substring(idx, idx + 3500)
        assertTrue("nonce 防重放缓存需按插入顺序淘汰，不能用无序 hashtable 随机删键", block.contains("AuthNonceQueue") || block.contains("Queue[string]"))
    }
}
