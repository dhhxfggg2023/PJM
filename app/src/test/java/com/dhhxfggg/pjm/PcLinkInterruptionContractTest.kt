package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** PJM-Link.ps1 中断/重传/新旧版本混用契约守卫。 */
class PcLinkInterruptionContractTest {
    private val script by lazy { File("../tools/pc-link/PJM-Link.ps1").readText(Charsets.UTF_8) }

    private fun fn(
        name: String,
        nextName: String,
    ): String {
        val s = script.indexOf("function $name")
        require(s >= 0) { "missing $name" }
        val e = script.indexOf("function $nextName", s + 10)
        return if (e > s) script.substring(s, e) else script.substring(s)
    }

    @Test
    fun pcAcceptsLegacyTokenHeaderAndDistinguishesLegacyServerProof() {
        val auth = fn("Test-PcRequestToken", "Get-RequestJson")
        assertTrue("电脑接收端必须兼容已发布 v2.3.6 发来的 X-PJM-Token 头", auth.contains("x-pjm-token"))
        assertTrue("401 必须带 X-PJM-Server-Time 供手机判断时钟偏差", script.contains("X-PJM-Server-Time"))
        val pull = fn("Get-PullStampMs", "New-PjmAuthNonce")
        assertTrue("电脑 pull 必须同时带 X-PJM-Token 以兼容只认明文令牌的旧版 App", pull.contains("X-PJM-Token"))
        assertTrue("pull 对旧 App（无回证头）不能误判回证失败，新 App 有回证头时才强校验", pull.contains("IsNullOrEmpty"))
    }

    @Test
    fun pullUsesImportedAtHealsPartAndSharesPushLedger() {
        val pull = fn("Get-PullStampMs", "New-PjmAuthNonce")
        assertTrue("日期目录优先用 importedAt（i 字段），缺 i 才回退 m，保证 pull 与 push 日期目录一致", pull.lowercase().contains("item.i"))
        assertTrue("416 或落盘大小不一致必须删除坏 .part 并允许本次内重下", pull.contains("416") && pull.contains("restartFromZero"))
        assertTrue("电脑 pull 落盘后也要写推送账本，避免电脑拉过的文件被手机再推一次", pull.contains("Add-PushLedgerEntry"))
    }

    @Test
    fun pushedFilesExposeOriginUuidAndFileResponseSupportsRange() {
        val srv = script.substring(script.indexOf("'/api/pc/files'"), script.indexOf("'/api/pc/file'", script.indexOf("'/api/pc/files'") + 10))
        assertTrue("/api/pc/files 必须带原始上传身份 u（查 .pjm-push.tsv 账本），供取回时继承身份", srv.contains("Ledger") && srv.contains("u =") && srv.contains("ConvertTo-Json"))
        val send = fn("Send-FileResponse", "Get-PushLedgerPath")
        assertTrue("Send-FileResponse 必须支持 Range 返回 206 与 Content-Range，供手机取回断点续传", send.contains("AddRange") || send.contains("Range"))
        assertTrue("支持 Range 时状态码 206 且 ContentLength64 为剩余长度", send.contains("206") && send.contains("Content-Range"))
    }

    @Test
    fun cancelledPushIsNotCountedAsFailure() {
        val fast = fn("Receive-FastUpload", "Invoke-FastUploadLoop")
        assertTrue("手机主动取消/断线导致 EOF 时不应计为失败并刷错误日志", fast.contains("取消") || fast.contains("aborted"))
    }

    @Test
    fun jsonArrayDeserializerNeverUnwrapsSingleItemArrayIntoDictionary() {
        val s = script.indexOf("function ConvertFrom-JsonFast")
        val block = script.substring(s, script.indexOf("function ConvertTo-JsonArray", s))
        assertTrue("单元素 JSON 数组必须保留为数组（逗号防拆包），否则 Count 变成键数 5", block.contains("return ," + "$" + "obj"))
        assertTrue("空结果也必须按数组返回", block.contains("return ,@()"))
    }
}
