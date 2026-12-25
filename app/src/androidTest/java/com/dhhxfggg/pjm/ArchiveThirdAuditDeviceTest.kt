package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 三轮复审修复的真机回归测试：覆盖 JVM/Robolectric 无法替代的真实文件锁、native 解压与 AndroidKeyStore 密码本。
 */
@RunWith(AndroidJUnit4::class)
class ArchiveThirdAuditDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun reset() {
        ArchivePasswordStore.clear(context)
        ArchivePasswordStore.setEnabled(context, true)
    }

    @Test
    fun contentEncryptedZipWrongPasswordListingDoesNotPoisonKeyStore() {
        val dir = File(context.cacheDir, "r3_list_" + System.nanoTime()).apply { mkdirs() }
        val zip = File(dir, "enc.zip")
        ZipFile(zip, "correctpw".toCharArray()).use { z ->
            val p =
                ZipParameters().apply {
                    fileNameInZip = "secret.txt"
                    isEncryptFiles = true
                    encryptionMethod = EncryptionMethod.AES
                }
            z.addStream(ByteArrayInputStream("secret content".toByteArray()), p)
        }
        // 先预置一个已保存的正确密码
        ArchivePasswordStore.remember(context, "correctpw")

        // 用错密码列目录：内容加密的 zip 依然返回 Ok(encrypted=true)，但绝不能把错密码写进密码本
        val wrongListing = ArchiveBrowser.list(zip, "totallyWrongPassword")
        assertTrue("错密码 list 返回 Ok: $wrongListing", wrongListing is ArchiveBrowser.Listing.Ok)
        assertTrue((wrongListing as ArchiveBrowser.Listing.Ok).encrypted)
        assertEquals("密码本不能被列目录写入的错密码污染", listOf("correctpw"), ArchivePasswordStore.candidates(context))

        // 用户随后提交错密码做条目预览：extractEntryWithSavedPassword 会先失败，再自动回落到密码本正确密码
        val out = File(dir, "out.txt")
        val hits = mutableListOf<String>()
        val res =
            ArchiveBrowser.extractEntryWithSavedPassword(
                archive = zip,
                entryPath = "secret.txt",
                target = out,
                explicitPassword = "totallyWrongPassword",
                savedPasswords = ArchivePasswordStore.candidates(context),
                onPasswordHit = { hit ->
                    hits.add(hit)
                    ArchivePasswordStore.remember(context, hit)
                },
            )
        assertEquals(ArchiveBrowser.ExtractResult.Ok, res)
        assertEquals(listOf("correctpw"), hits)
        assertEquals("密码本应把命中的正确密码保持在队首", listOf("correctpw"), ArchivePasswordStore.candidates(context))
    }

    @Test
    fun duplicateZipEntriesExtractExactOrdinalOnDevice() {
        val dir = File(context.cacheDir, "r3_dup_" + System.nanoTime()).apply { mkdirs() }
        val zip = File(dir, "dup.zip")
        writeDuplicateZip(zip, "a.txt", "alpha".toByteArray(), "beta".toByteArray())
        val listing = ArchiveBrowser.list(zip) as ArchiveBrowser.Listing.Ok
        assertEquals(2, listing.entries.size)
        val o0 = File(dir, "o0.txt")
        val o1 = File(dir, "o1.txt")
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(zip, "a.txt", o0, null, listing.entries[0].ordinal))
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(zip, "a.txt", o1, null, listing.entries[1].ordinal))
        assertEquals("alpha", o0.readText())
        assertEquals("beta", o1.readText())
    }

    @Test
    fun encrypted7zWrongPasswordFallsBackToKeyStoreOnDevice() {
        val dir = File(context.cacheDir, "r3_7z_" + System.nanoTime()).apply { mkdirs() }
        val sevenZ = File(dir, "enc.7z")
        SevenZOutputFile(sevenZ, "sevenRight".toCharArray()).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val body = "device 7z secret payload".toByteArray()
            out.putArchiveEntry(
                SevenZArchiveEntry().apply {
                    name = "s.txt"
                    setSize(body.size.toLong())
                },
            )
            out.write(body)
            out.closeArchiveEntry()
        }
        ArchivePasswordStore.remember(context, "sevenRight")
        assertEquals(
            "加密 7z 错密码必须报 NeedPassword 以回落密码本",
            ArchiveBrowser.ExtractResult.NeedPassword,
            ArchiveBrowser.extractEntry(sevenZ, "s.txt", File(dir, "wrong.bin"), "bad7zpw"),
        )
        val target = File(dir, "ok.txt")
        val res =
            ArchiveBrowser.extractEntryWithSavedPassword(
                archive = sevenZ,
                entryPath = "s.txt",
                target = target,
                explicitPassword = "bad7zpw",
                savedPasswords = ArchivePasswordStore.candidates(context),
            )
        assertEquals(ArchiveBrowser.ExtractResult.Ok, res)
        assertEquals("device 7z secret payload", target.readText())
        assertFalse(target.readText().contains("bad7zpw"))
    }

    private fun writeDuplicateZip(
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
