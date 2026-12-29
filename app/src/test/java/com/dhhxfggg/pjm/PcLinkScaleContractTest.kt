package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S37 电脑端大文件量传输契约：电脑文件远多于手机时也不能拖垮两端。 */
class PcLinkScaleContractTest {
    private val script by lazy { File("../tools/pc-link/PJM-Link.ps1").readText(Charsets.UTF_8) }

    @Test
    fun pushedEndpointSupportsScopedDirectoryQueryAndAvoidsPerFileStat() {
        val block = script.substringAfter("'/api/pc/pushed' {").substringBefore("'/api/pc/pull' {")
        assertTrue("支持按 cat/date 目录范围只查本次相关账本项", block.contains("query['cat']") && block.contains("query['date']"))
        assertTrue("目录内文件先用 EnumerateFiles 流式建 HashSet，不在循环里对每个键 Test-Path 几万次", block.contains("EnumerateFiles") && block.contains("HashSet"))
    }

    @Test
    fun pullJobPagesThroughAllPhoneFilesAndDoesNotRewriteWholeLedgerPerFile() {
        val job = script.substringAfter("function Invoke-PullJob {").substringBefore("function Stop-Pull {")
        assertTrue("拉取手机清单必须带 limit/offset 分页循环", job.contains("offset=") && job.contains("limit="))
        assertTrue("兼容旧 App 忽略 offset 时检测到重复页必须停止翻页", job.contains("seenPaths") && job.contains("\u0024addedThisPage -eq 0"))
        val loopBody = job.substringAfter("foreach (\u0024item in \u0024items) {").substringBefore("if (\u0024task.failed -gt 0)")
        assertTrue("账本必须按 3 秒或满 20 条攒批节流落盘，不能每收 1 个文件重写一次", loopBody.contains("\u0024lastLedgerSaveAt") && loopBody.contains("\u0024ledgerDirty"))
    }

    @Test
    fun pullSupportsOptionalCategoriesFilter() {
        val job = script.substringAfter("function Invoke-PullJob {").substringBefore("function Stop-Pull {")
        assertTrue("Invoke-PullJob 必须支持可选 Categories 参数过滤", job.contains("\u0024Categories"))
    }

    @Test
    fun incomingUploadInvalidatesPushedCacheSoNextPrecheckSeesNewFiles() {
        val ledgerFn = script.substringAfter("function Add-PushLedgerEntry {")
        val body = ledgerFn.substringBefore("`nfunction ")
        assertTrue("新增推送账本条目时必须失效已传清单缓存，避免 10 秒内预筛看不到刚收到的文件", body.contains("PushedCacheAt") || body.contains("PushedScopeCache"))
    }
}
