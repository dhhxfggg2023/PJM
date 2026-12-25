package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.RetryLaunchGate
import com.dhhxfggg.pjm.ui.viewmodel.operationErrorTone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 三轮复审修复的回归守卫。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchiveThirdAuditRegressionTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        CabinetTasks.resetForTest()
    }

    @Test
    fun retryGateKeepsQueuedItemWhenScopeCancelledWhileWaitingForBusySlot() =
        runBlocking {
            val launched = ConcurrentLinkedQueue<String>()
            val busy = AtomicBoolean(true)
            val gate =
                RetryLaunchGate<String>(
                    // 模拟真实执行器：投递后 Service 立刻占住占位，gate 才会继续投下一项
                    onLaunch = {
                        launched.add(it)
                        busy.set(true)
                    },
                    pollIntervalMs = 50L,
                )

            val firstScopeJob = SupervisorJob()
            val firstScope = CoroutineScope(firstScopeJob + Dispatchers.Default)
            gate.enqueue(firstScope, "first") { busy.get() }
            gate.enqueue(firstScope, "second") { busy.get() }

            delay(150)
            assertEquals("占位忙时一项都不能投递", 0, launched.size)
            firstScopeJob.cancel()
            delay(150)

            assertEquals("取消协程不得吞掉排队中的重试请求", 2, gate.pendingCount)

            val secondScopeJob = SupervisorJob()
            val secondScope = CoroutineScope(secondScopeJob + Dispatchers.Default)
            gate.enqueue(secondScope, "third") { busy.get() }
            // 每次放行占位后应投递下一项，直到三项都投递出去
            withTimeout(5000) {
                while (launched.size < 3) {
                    busy.set(false)
                    delay(30)
                }
            }
            assertEquals("顺序必须保持", listOf("first", "second", "third"), launched.toList())
            secondScopeJob.cancel()
        }

    @Test
    fun terminalProgressDoesNotReleaseSlotOwnedByTaskOwner() {
        val taskId = CabinetTasks.TASK_STORE
        assertTrue(CabinetTasks.tryBeginOperation(taskId))
        CabinetTasks.updateProgress(1f, "done", taskId = taskId)
        assertTrue("终态横幅不释放占位：由 owner 在 finally 释放", CabinetTasks.isTaskRunning(taskId))
        assertFalse("同一 taskId 不得被第二个任务并发抢占", CabinetTasks.tryBeginOperation(taskId))
        CabinetTasks.endOperation(taskId, keepBanner = true)
        assertFalse(CabinetTasks.isTaskRunning(taskId))
    }

    @Test
    fun unencryptedZipWithBrokenCrcReportsFailedNotNeedPassword() {
        val zip = File(context.cacheDir, "crc_broken_unenc.zip")
        writeSingleEntryZip(zip, "plain.txt", "plain body content".toByteArray(), corruptCrc = true)
        val listing = ArchiveBrowser.list(zip)
        assertTrue(listing is ArchiveBrowser.Listing.Ok)
        assertFalse("未加密包不得标记 encrypted", (listing as ArchiveBrowser.Listing.Ok).encrypted)
        val target = File(context.cacheDir, "crc_broken_out.txt")
        assertEquals(
            "未加密条目 CRC 损坏是文件损坏，不能误报需要密码",
            ArchiveBrowser.ExtractResult.Failed,
            ArchiveBrowser.extractEntry(zip, "plain.txt", target, null),
        )
    }

    @Test
    fun encryptedEntryFallsBackToSavedPasswordWhenExplicitPasswordWrong() {
        val zip = File(context.cacheDir, "enc_fallback.zip")
        ZipFile(zip, "rightpw".toCharArray()).use { z ->
            val p =
                ZipParameters().apply {
                    fileNameInZip = "secret.txt"
                    isEncryptFiles = true
                    encryptionMethod = EncryptionMethod.AES
                }
            z.addStream(ByteArrayInputStream("secret body".toByteArray()), p)
        }
        val target = File(context.cacheDir, "enc_fallback_out.txt")
        val hit = mutableListOf<String>()
        val result =
            ArchiveBrowser.extractEntryWithSavedPassword(
                archive = zip,
                entryPath = "secret.txt",
                target = target,
                explicitPassword = "userTypedWrong",
                savedPasswords = listOf("wrongToo", "rightpw"),
                onPasswordHit = { hit.add(it) },
            )
        assertEquals("显式密码错必须继续试密码本候选", ArchiveBrowser.ExtractResult.Ok, result)
        assertEquals(listOf("rightpw"), hit)
        assertEquals("secret body", target.readText())
    }

    @Test
    fun duplicateEntryNamesExtractDistinctContentByOrdinal() {
        val zip = File(context.cacheDir, "dup_ordinal.zip")
        writeDuplicateEntryZip(zip, "a.txt", "first".toByteArray(), "second".toByteArray())
        val listing = ArchiveBrowser.list(zip) as ArchiveBrowser.Listing.Ok
        assertEquals("同名条目都要出现在列表里", 2, listing.entries.size)
        assertNotEquals(
            "同名条目必须有不同的 ordinal，否则 LazyColumn key 会重复",
            listing.entries[0].ordinal,
            listing.entries[1].ordinal,
        )
        val out0 = File(context.cacheDir, "dup0.txt")
        val out1 = File(context.cacheDir, "dup1.txt")
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(zip, "a.txt", out0, null, listing.entries[0].ordinal))
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(zip, "a.txt", out1, null, listing.entries[1].ordinal))
        assertEquals("first", out0.readText())
        assertEquals("second", out1.readText())
    }

    @Test
    fun encrypted7zWrongPasswordReportsNeedPasswordAndFallsBackToSaved() {
        val sevenZ = File(context.cacheDir, "enc_wrong7z.7z")
        org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(sevenZ, "7zright".toCharArray()).use { out ->
            out.setContentCompression(org.apache.commons.compress.archivers.sevenz.SevenZMethod.LZMA2)
            val body = "seven zip body content".toByteArray()
            out.putArchiveEntry(
                org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry().apply {
                    name = "s.txt"
                    setSize(body.size.toLong())
                },
            )
            out.write(body)
            out.closeArchiveEntry()
        }
        assertEquals(
            "加密 7z 显式密码错必须返回 NeedPassword 而不是 Failed（否则既不试密码本也不弹密码框）",
            ArchiveBrowser.ExtractResult.NeedPassword,
            ArchiveBrowser.extractEntry(sevenZ, "s.txt", File(context.cacheDir, "7z_w.txt"), "wrongpw"),
        )
        val target = File(context.cacheDir, "7z_right.txt")
        val result =
            ArchiveBrowser.extractEntryWithSavedPassword(
                archive = sevenZ,
                entryPath = "s.txt",
                target = target,
                explicitPassword = "wrongpw",
                savedPasswords = listOf("7zright"),
            )
        assertEquals("7z 显式错密码后必须能回落到密码本正确密码", ArchiveBrowser.ExtractResult.Ok, result)
        assertEquals("seven zip body content", target.readText())
    }

    @Test
    fun headerEncrypted7zListingWithWrongPasswordReturnsNeedPasswordNotCorruptChecksum() {
        val hdr = File(context.cacheDir, "hdr7z_list.7z")
        javaClass.classLoader!!.getResourceAsStream("sevenz-encrypted-header.7z")!!.use { inp ->
            hdr.writeBytes(inp.readBytes())
        }
        val noPw = ArchiveBrowser.list(hdr, null)
        assertEquals("无密码加密头必须报需要密码", ArchiveBrowser.Listing.Failed(ArchiveBrowser.REASON_NEED_PASSWORD), noPw)
        val wrongPw = ArchiveBrowser.list(hdr, "definitelyWrong")
        assertEquals("加密头给错密码必须报需要密码，不能报 Checksum verification failed", ArchiveBrowser.Listing.Failed(ArchiveBrowser.REASON_NEED_PASSWORD), wrongPw)
        val rightPw = ArchiveBrowser.list(hdr, "PjmHeaderSecret")
        assertTrue("正确密码应能列出加密头目录，实际=$rightPw", rightPw is ArchiveBrowser.Listing.Ok)
        assertTrue((rightPw as ArchiveBrowser.Listing.Ok).encrypted)
    }

    @Test
    fun headerEncrypted7zWrongPasswordOnEntryReportsNeedPassword() {
        val hdr = File(context.cacheDir, "hdr7z_entry.7z")
        javaClass.classLoader!!.getResourceAsStream("sevenz-encrypted-header.7z")!!.use { inp ->
            hdr.writeBytes(inp.readBytes())
        }
        val ok = ArchiveBrowser.list(hdr, "PjmHeaderSecret") as ArchiveBrowser.Listing.Ok
        val entry = ok.entries.first()
        assertEquals(
            ArchiveBrowser.ExtractResult.NeedPassword,
            ArchiveBrowser.extractEntry(hdr, entry.path, File(context.cacheDir, "he_w.bin"), "badpw", entry.ordinal),
        )
    }

    @Test
    fun duplicate7zEntryNamesExtractDistinctContentByOrdinal() {
        val sevenZ = File(context.cacheDir, "dup7z.7z")
        org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(sevenZ).use { out ->
            out.setContentCompression(org.apache.commons.compress.archivers.sevenz.SevenZMethod.LZMA2)
            listOf("first7z", "second7z").forEach { text ->
                val b = text.toByteArray()
                out.putArchiveEntry(
                    org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry().apply {
                        name = "same.txt"
                        setSize(b.size.toLong())
                    },
                )
                out.write(b)
                out.closeArchiveEntry()
            }
        }
        val listing = ArchiveBrowser.list(sevenZ) as ArchiveBrowser.Listing.Ok
        assertEquals(2, listing.entries.size)
        val out0 = File(context.cacheDir, "d7z0.txt")
        val out1 = File(context.cacheDir, "d7z1.txt")
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(sevenZ, "same.txt", out0, null, listing.entries[0].ordinal))
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(sevenZ, "same.txt", out1, null, listing.entries[1].ordinal))
        assertEquals("first7z", out0.readText())
        assertEquals("second7z", out1.readText())
    }

    @Test
    fun retryGateCancelledJobDoesNotResurrectAndKeepsQueueForNextEnqueue() =
        runBlocking {
            val launched = ConcurrentLinkedQueue<Int>()
            val scopeJob = SupervisorJob()
            val scope = CoroutineScope(scopeJob + Dispatchers.Default)
            val busy = AtomicBoolean(true)
            val gate =
                RetryLaunchGate<Int>(
                    onLaunch = {
                        launched.add(it)
                        busy.set(true)
                    },
                    pollIntervalMs = 30L,
                )
            val firstJob = gate.enqueue(scope, 1) { busy.get() }
            gate.enqueue(scope, 2) { busy.get() }
            delay(150)
            // 单独取消 drain 协程本身（外层 ViewModel scope 仍存活）
            firstJob.cancel()
            firstJob.join()
            assertEquals("取消前占位忙，不应已投递", 0, launched.size)
            assertEquals("取消后队列里的项必须保留，不能丢", 2, gate.pendingCount)
            busy.set(false)
            delay(300)
            assertEquals("被取消的 drain Job 不得自动复活偷偷投递", 0, launched.size)
            // 下一次 enqueue（例如用户又确认了一个密码）能把保留的队列重新拉起来按序投递
            busy.set(true)
            gate.enqueue(scope, 3) { busy.get() }
            withTimeout(5000) {
                while (launched.size < 3) {
                    busy.set(false)
                    delay(20)
                }
            }
            assertEquals(listOf(1, 2, 3), launched.toList())
            scopeJob.cancel()
        }

    @Test
    fun cancelledOperationResultUsesInfoToneInsteadOfWarning() {
        assertEquals(
            com.dhhxfggg.pjm.domain.util.AppNoticeBus.Tone.Info,
            operationErrorTone(
                com.dhhxfggg.pjm.domain.util.OperationResult
                    .Error("store", "操作已取消", cancelled = true),
            ),
        )
        assertEquals(
            com.dhhxfggg.pjm.domain.util.AppNoticeBus.Tone.Warning,
            operationErrorTone(
                com.dhhxfggg.pjm.domain.util.OperationResult
                    .Error("store", "读取失败", cancelled = false),
            ),
        )
    }

    private fun writeSingleEntryZip(
        file: File,
        name: String,
        body: ByteArray,
        corruptCrc: Boolean,
    ) {
        val rawName = name.toByteArray()
        val crc =
            java.util.zip
                .CRC32()
                .apply { update(body) }
                .value
        val headerCrc = if (corruptCrc) crc xor 0xFFFFL else crc
        val bos = ByteArrayOutputStream()

        fun u16(v: Int) = bos.write(byteArrayOf(v.toByte(), (v ushr 8).toByte()))

        fun u32(v: Long) = bos.write(byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte()))
        u32(0x04034b50)
        u16(20)
        u16(0)
        u16(0)
        u16(0)
        u16(0)
        u32(headerCrc)
        u32(body.size.toLong())
        u32(body.size.toLong())
        u16(rawName.size)
        u16(0)
        bos.write(rawName)
        bos.write(body)
        val cdOff = bos.size()
        u32(0x02014b50)
        u16(20)
        u16(20)
        u16(0)
        u16(0)
        u16(0)
        u16(0)
        u32(headerCrc)
        u32(body.size.toLong())
        u32(body.size.toLong())
        u16(rawName.size)
        u16(0)
        u16(0)
        u16(0)
        u16(0)
        u32(0)
        u32(0)
        bos.write(rawName)
        val cdSize = bos.size() - cdOff
        u32(0x06054b50)
        u16(0)
        u16(0)
        u16(1)
        u16(1)
        u32(cdSize.toLong())
        u32(cdOff.toLong())
        u16(0)
        file.writeBytes(bos.toByteArray())
    }

    private fun writeDuplicateEntryZip(
        file: File,
        name: String,
        first: ByteArray,
        second: ByteArray,
    ) {
        val rawName = name.toByteArray()

        fun local(body: ByteArray): ByteArray {
            val b = ByteArrayOutputStream()

            fun u16(v: Int) = b.write(byteArrayOf(v.toByte(), (v ushr 8).toByte()))

            fun u32(v: Long) = b.write(byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte()))
            val crc =
                java.util.zip
                    .CRC32()
                    .apply { update(body) }
                    .value
            u32(0x04034b50)
            u16(20)
            u16(0)
            u16(0)
            u16(0)
            u16(0)
            u32(crc)
            u32(body.size.toLong())
            u32(body.size.toLong())
            u16(rawName.size)
            u16(0)
            b.write(rawName)
            b.write(body)
            return b.toByteArray()
        }
        val l1 = local(first)
        val l2 = local(second)
        val bos = ByteArrayOutputStream()

        fun u16(v: Int) = bos.write(byteArrayOf(v.toByte(), (v ushr 8).toByte()))

        fun u32(v: Long) = bos.write(byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte()))
        bos.write(l1)
        bos.write(l2)
        val cdOff = bos.size()

        fun central(
            body: ByteArray,
            offset: Int,
        ) {
            val crc =
                java.util.zip
                    .CRC32()
                    .apply { update(body) }
                    .value
            u32(0x02014b50)
            u16(20)
            u16(20)
            u16(0)
            u16(0)
            u16(0)
            u16(0)
            u32(crc)
            u32(body.size.toLong())
            u32(body.size.toLong())
            u16(rawName.size)
            u16(0)
            u16(0)
            u16(0)
            u16(0)
            u32(0)
            u32(offset.toLong())
            bos.write(rawName)
        }
        central(first, 0)
        central(second, l1.size)
        val cdSize = bos.size() - cdOff
        u32(0x06054b50)
        u16(0)
        u16(0)
        u16(2)
        u16(2)
        u32(cdSize.toLong())
        u32(cdOff.toLong())
        u16(0)
        file.writeBytes(bos.toByteArray())
    }
}
