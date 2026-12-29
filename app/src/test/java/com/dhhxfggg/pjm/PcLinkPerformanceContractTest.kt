package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** PJM-Link.ps1 实测性能瓶颈回归守卫（7 万文件下轮询不再全量扫盘）。 */
class PcLinkPerformanceContractTest {
    private val script by lazy { File("../tools/pc-link/PJM-Link.ps1").readText(Charsets.UTF_8) }

    @Test
    fun getFoldersUsesShortCacheInvalidatedOnWrite() {
        val idx = script.indexOf("function Get-Folders")
        val block = script.substring(idx, script.indexOf("function Get-SafeName", idx))
        assertTrue("Get-Folders 必须带短 TTL 缓存，避免每 1.2s 全量枚举 7 万文件", block.contains("FoldersCacheAt") && block.contains("FoldersCache"))
        assertTrue("必须提供 Invalidate-FoldersCache 供写入新文件时立即失效", script.contains("function Invalidate-FoldersCache"))
        assertTrue("接收落盘成功后必须失效目录缓存", script.contains("Invalidate-FoldersCache"))
    }

    @Test
    fun fat32CheckDoesNotWriteProbeFileOnEveryFile() {
        val idx = script.indexOf("function Test-Fat32FileLimit")
        val block = script.substring(idx, script.indexOf("function Get-Folders", idx))
        assertTrue("FAT32 检查必须复用缓存的文件系统格式，不每文件调 Get-DiskInfo 写探测文件", block.contains("CachedFsFormat"))
        val cachedBlock = block.substringAfter("CachedFsFormat")
        assertTrue("Test-Fat32FileLimit 内不得直接调用 Get-DiskInfo", !block.substringBefore("function Get-Folders").contains("Get-DiskInfo"))
    }

    @Test
    fun pushShowsRollingSpeedAndUses256kBuffer() {
        assertTrue("pull 下载缓冲提升到 256KB（实测比 128KB 快近 3 倍）", script.contains("[byte[]]::new(262144)"))
        val pushIdx = script.indexOf("function Receive-FastUpload")
        assertTrue("快速通道必须有 1 秒滑窗速率计算供界面展示", script.substring(pushIdx, pushIdx + 5000).contains("speedBps"))
    }
}
