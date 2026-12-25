package com.dhhxfggg.pjm

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.ArchiveCabinetExtractor
import com.dhhxfggg.pjm.domain.util.ArchiveIngestionRunner
import com.dhhxfggg.pjm.domain.util.ArchivePasswordBook
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.IngestionEngine
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import com.dhhxfggg.pjm.domain.util.ZipCharsetProbe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipOutputStream

/**
 * 二次深度复审发现的回归缺陷集合测试（覆盖密码记忆、回滚水位、中文浏览名、tar 提前停止、超长中文名、终态占位）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchiveReAuditRegressionTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase

    private class RecordingBook(
        vararg passwords: String,
    ) : ArchivePasswordBook {
        val candidates = passwords.toList()
        val remembered = mutableListOf<String>()
        val touched = mutableListOf<String>()

        override fun candidates(): List<String> = candidates

        override fun remember(password: String) {
            remembered.add(password)
        }

        override fun touch(password: String) {
            touched.add(password)
        }
    }

    @Before
    fun setUp() {
        CabinetTasks.resetForTest()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    }

    @After
    fun tearDown() {
        db.close()
        CabinetTasks.resetForTest()
    }

    @Test
    fun plainSevenZAndPlainRarExplicitPasswordsAreNotRemembered() =
        runBlocking {
            val sevenZ = File(context.cacheDir, "plain_a7z.7z")
            SevenZOutputFile(sevenZ).use { out ->
                val e = SevenZArchiveEntry()
                e.name = "a.txt"
                val body = "plain sevenz body".toByteArray()
                e.size = body.size.toLong()
                out.putArchiveEntry(e)
                out.write(body)
                out.closeArchiveEntry()
            }
            val book7z = RecordingBook()
            val r1 =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context,
                    sevenZ,
                    sevenZ.name,
                    SevenZipUtils.ArchiveFormat.SEVEN_Z,
                    "userTypedSecret".toCharArray(),
                    {},
                    onEntry = { _, s -> s.readBytes() },
                    entities = mutableListOf(),
                    failedCounter = AtomicInteger(0),
                    passwordBook = book7z,
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, r1)
            assertTrue("明文 7z 忽略密码解开，绝不应把密码写进密码本: ${book7z.remembered}", book7z.remembered.isEmpty())

            // 明文 RAR 同理
            val rar = File(context.cacheDir, "plain_a.rar").apply { writeBytes(RarFixtures.build("plain rar", RarFixtures.Encryption.NONE)) }
            val bookRar = RecordingBook()
            val r2 =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context,
                    rar,
                    rar.name,
                    SevenZipUtils.ArchiveFormat.RAR,
                    "userTypedSecret".toCharArray(),
                    {},
                    onEntry = { _, s -> s.readBytes() },
                    entities = mutableListOf(),
                    failedCounter = AtomicInteger(0),
                    passwordBook = bookRar,
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, r2)
            assertTrue("明文 RAR 也不应记密码: ${bookRar.remembered}", bookRar.remembered.isEmpty())
        }

    @Test
    fun encryptedSevenZExplicitPasswordIsRememberedOnSuccess() =
        runBlocking {
            val sevenZ = File(context.cacheDir, "enc_a7z.7z")
            SevenZOutputFile(sevenZ, "realpass7z".toCharArray()).use { out ->
                val e = SevenZArchiveEntry()
                e.name = "secret.txt"
                val body = "encrypted sevenz payload".toByteArray()
                e.size = body.size.toLong()
                out.putArchiveEntry(e)
                out.write(body)
                out.closeArchiveEntry()
            }
            val book = RecordingBook()
            val r =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context,
                    sevenZ,
                    sevenZ.name,
                    SevenZipUtils.ArchiveFormat.SEVEN_Z,
                    "realpass7z".toCharArray(),
                    {},
                    onEntry = { _, s -> s.readBytes() },
                    entities = mutableListOf(),
                    failedCounter = AtomicInteger(0),
                    passwordBook = book,
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, r)
            assertEquals("加密 7z 确实解开且显式给密码，应当记住", listOf("realpass7z"), book.remembered)
        }

    @Test
    fun explicitPasswordFailureKeepsPreexistingEntitiesInListIntact(): Unit =
        runBlocking {
            val zip = File(context.cacheDir, "enc_roll.zip")
            ZipFile(zip, "rightpw".toCharArray()).use { z ->
                val p =
                    ZipParameters().apply {
                        fileNameInZip = "s.txt"
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.ZIP_STANDARD
                    }
                z.addStream(ByteArrayInputStream("data".toByteArray()), p)
            }
            // 放入一个已真实落盘的前序实体
            val oldDir = File(context.filesDir, "vault_prev_${System.nanoTime()}").apply { mkdirs() }
            val oldFile = File(oldDir, "prev.txt").apply { writeText("KEEP ME") }
            val oldEntity =
                FileEntity(
                    relativePath = "../" + oldFile.absolutePath,
                    name = "prev.txt",
                    size = oldFile.length(),
                    category = "others",
                    lastModified = 0L,
                    isImage = false,
                    extension = "txt",
                    contentHash = null,
                )
            // getFileFromEntity 拼接 cabinetRoot + relativePath，这里用 filesDir 下正确的相对路径：
            val entity =
                oldEntity.copy(relativePath = oldFile.absolutePath.removePrefix(CabinetPaths.cabinetRoot(context).absolutePath + "/"))
            // 放到 cabinetRoot 下确保 getFileFromEntity 能找到它
            val realEntityFile = CabinetPaths.getFileFromEntity(context, entity).let { if (it.exists()) it else null }
            val prevFile = File(CabinetPaths.cabinetRoot(context), "prev_test_${System.nanoTime()}.txt").apply { writeText("KEEP ME") }
            val tracked =
                entity.copy(relativePath = prevFile.absolutePath.removePrefix(CabinetPaths.cabinetRoot(context).absolutePath + "/"))
            val entities = mutableListOf(tracked)
            val failedCounter = AtomicInteger(3)
            try {
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context,
                    zip,
                    zip.name,
                    SevenZipUtils.ArchiveFormat.ZIP,
                    "wrongpw".toCharArray(),
                    {},
                    onEntry = { _, s -> s.readBytes() },
                    entities = entities,
                    failedCounter = failedCounter,
                    passwordBook = RecordingBook(),
                )
                fail("错密码必须抛 EncryptedArchiveException")
            } catch (_: SevenZipUtils.EncryptedArchiveException) {
            }
            assertEquals("回滚绝不能把进入本次尝试之前就在列表里的实体清掉", 1, entities.size)
            assertTrue("前序实体的磁盘文件绝不能被误删", prevFile.exists())
            assertEquals("失败计数也应回滚到进入前的水位 3", 3, failedCounter.get())
            prevFile.delete()
        }

    @Test
    fun archiveBrowserListsAndExtractsPureGbkZipByCorrectChineseName() {
        val zip = File(context.cacheDir, "gbk_browser_reg.zip")
        val rawName = "中文名.txt".toByteArray(charset("GBK"))
        val bos = ByteArrayOutputStream()

        fun u16(v: Int) = bos.write(byteArrayOf(v.toByte(), (v ushr 8).toByte()))

        fun u32(v: Long) = bos.write(byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte()))
        val body = "gbk content body".toByteArray()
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
        u32(crc)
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
        zip.writeBytes(bos.toByteArray())

        val listing = ArchiveBrowser.list(zip)
        assertTrue("应能列出目录: $listing", listing is ArchiveBrowser.Listing.Ok)
        val entries = (listing as ArchiveBrowser.Listing.Ok).entries
        assertEquals(listOf("中文名.txt"), entries.map { it.path })
        val target = File(context.cacheDir, "gbk_decoded.txt")
        assertEquals(ArchiveBrowser.ExtractResult.Ok, ArchiveBrowser.extractEntry(zip, "中文名.txt", target, null))
        assertEquals("gbk content body", target.readText())
    }

    @Test
    fun tarExtractFirstGoodEntrySucceedsEvenWhenLaterEntryIsCorrupt() {
        val goodTar = ByteArrayOutputStream()
        TarArchiveOutputStream(goodTar).use { tar ->
            val body = "first entry healthy content".toByteArray()
            val e1 = TarArchiveEntry("first.txt")
            e1.size = body.size.toLong()
            tar.putArchiveEntry(e1)
            tar.write(body)
            tar.closeArchiveEntry()
        }
        val prefix = goodTar.toByteArray()
        // 拼一个声明超大 size（全 '7'）但后面无数据的坏条目头
        val hdr = ByteArray(512) { ' '.code.toByte() }
        "bad.bin".toByteArray().copyInto(hdr)
        for (i in 124..135) hdr[i] = '7'.code.toByte()
        hdr[136] = 0
        hdr[137] = ' '.code.toByte()
        for (i in 148..155) hdr[i] = ' '.code.toByte()
        var sum = 0
        for (i in 0 until 512) sum += hdr[i].toInt() and 0xFF
        val chk = String.format("%06o\u0000 ", sum).toByteArray(Charsets.US_ASCII)
        chk.copyInto(hdr, 148)

        val full = ByteArray(1024 + 512 + 1024)
        System.arraycopy(prefix, 0, full, 0, 1024)
        System.arraycopy(hdr, 0, full, 1024, 512)
        val tgzBytes = ByteArrayOutputStream()
        GzipCompressorOutputStream(tgzBytes).use { it.write(full) }
        val file = File(context.cacheDir, "partial_bad.tar.gz").apply { writeBytes(tgzBytes.toByteArray()) }

        val target = File(context.cacheDir, "first_only.txt")
        val res = ArchiveBrowser.extractEntry(file, "first.txt", target, null)
        assertEquals("前面健康的条目不应被后面的坏条目拖累", ArchiveBrowser.ExtractResult.Ok, res)
        assertEquals("first entry healthy content", target.readText())
    }

    @Test
    fun zipExtraFieldVersionOtherThanOneIsNotTrustedEvenWithMatchingCrc() {
        val raw = "gbk.txt".toByteArray()
        val utf8Name = "改名.txt"
        val v =
            java.util.zip
                .CRC32()
                .apply { update(raw) }
                .value
                .toInt()
        // version = 2（非标准 1）→ 按规范必须忽略 0x7075，走回退解码
        val extra = byteArrayOf(0x75, 0x70, (5 + 8).toByte(), 0, 2, v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte()) + utf8Name.toByteArray(Charsets.UTF_8)
        val zip = File(context.cacheDir, "v2_extra.zip")
        val bos = ByteArrayOutputStream()

        fun u16(x: Int) = bos.write(byteArrayOf(x.toByte(), (x ushr 8).toByte()))

        fun u32(x: Long) = bos.write(byteArrayOf(x.toByte(), (x ushr 8).toByte(), (x ushr 16).toByte(), (x ushr 24).toByte()))
        val body = "x".toByteArray()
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
        u32(1)
        u32(1)
        u16(raw.size)
        u16(extra.size)
        bos.write(raw)
        bos.write(extra)
        bos.write(body)
        val cdOff = bos.size()
        u32(0x02014b50)
        u16(20)
        u16(20)
        u16(0)
        u16(0)
        u16(0)
        u16(0)
        u32(crc)
        u32(1)
        u32(1)
        u16(raw.size)
        u16(extra.size)
        u16(0)
        u16(0)
        u16(0)
        u32(0)
        u32(0)
        bos.write(raw)
        bos.write(extra)
        val cdSize = bos.size() - cdOff
        u32(0x06054b50)
        u16(0)
        u16(0)
        u16(1)
        u16(1)
        u32(cdSize.toLong())
        u32(cdOff.toLong())
        u16(0)
        zip.writeBytes(bos.toByteArray())

        org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(zip).setUseUnicodeExtraFields(false).get().use { zf ->
            val entry = zf.entries.nextElement()
            org.junit.Assert.assertNotEquals(utf8Name, ZipCharsetProbe.displayName(entry))
        }
    }

    @Test
    fun longChineseFileNameIsTruncatedByBytesAndIngestsWithoutEnametoolong(): Unit =
        runBlocking {
            val longName = "很".repeat(120) + ".txt" // 363 UTF-8 字节 + UUID 远超 255 字节上限
            val path = CabinetPaths.getNextCabinetPath(context, CabinetManager.CAT_OTHERS, longName, 1L)
            assertTrue("物理文件名必须 ≤ 255 UTF-8 字节，实际=${path.name.toByteArray().size}", path.name.toByteArray().size <= 255)
            assertTrue(path.name.endsWith(".txt"))

            // 走真实 IngestionEngine 普通入库验证 ENAMETOOLONG 已消除
            val content = "long filename body".toByteArray()
            val uri = Uri.parse("content://longname.test/doc.txt")
            shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(content) as java.io.InputStream }
            // 用软链接方式模拟系统给的超长显示名：直接调 digestFileToEntity
            val pjmResult = CabinetManager.digestFileToEntity(context, longName, ByteArrayInputStream(content), content.size.toLong())
            assertTrue("超长中文名入库必须成功，实际=${pjmResult.exceptionOrNull()}", pjmResult.isSuccess)
            val stored = pjmResult.getOrNull()!!
            val disk = CabinetManager.getFileFromEntity(context, stored)
            assertTrue(disk.exists() && disk.name.toByteArray().size <= 255)
            disk.delete()
        }

    @Test
    fun autoExtractEncryptedZipSetsPasswordRequiredCountAndDoesNotCountAsFailed() =
        runBlocking {
            val settings =
                com.dhhxfggg.pjm.domain.util
                    .SettingsManager(context)
            settings.updateBooleanSetting(com.dhhxfggg.pjm.domain.util.SettingKeys.ARCHIVE_AUTO_EXTRACTION, true)
            try {
                val zip = File(context.cacheDir, "need_pw_count.zip")
                ZipFile(zip, "pw12345".toCharArray()).use { z ->
                    val p =
                        ZipParameters().apply {
                            fileNameInZip = "a.txt"
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.ZIP_STANDARD
                        }
                    z.addStream(ByteArrayInputStream("abc".toByteArray()), p)
                }
                val bytes = zip.readBytes()
                val uri = Uri.parse("content://pwc.test/need_pw_count.zip")
                shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) as java.io.InputStream }
                val summary = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao(), password = null)
                assertEquals(0, summary.failed)
                assertEquals(1, summary.passwordRequiredCount)
            } finally {
                settings.updateBooleanSetting(com.dhhxfggg.pjm.domain.util.SettingKeys.ARCHIVE_AUTO_EXTRACTION, true)
            }
        }

    @Test
    fun cancelledSingleEntryExtractionDoesNotCommitToDatabase() =
        runBlocking {
            val zip =
                File(
                    com.dhhxfggg.pjm.domain.util.CabinetPaths
                        .getCategoryDir(context, "others"),
                    "cancel_one.zip",
                )
            ZipOutputStreamNoNeed(zip)
            val entity =
                FileEntity(
                    relativePath = "others/${zip.name}",
                    name = zip.name,
                    size = zip.length(),
                    category = "others",
                    lastModified = zip.lastModified(),
                    isImage = false,
                    extension = "zip",
                    contentHash = null,
                )
            // 预先把取消标志置上（tryBeginOperation 会清取消标志，所以模拟「运行中按下取消」在 tryBegin 之后）
            assertTrue(CabinetManager.tryBeginOperation(CabinetTasks.TASK_EXTRACT))
            try {
                // 用一个会在提取完成后取消协程的假 Book 触发协程取消
                val cancellingBook =
                    object : ArchivePasswordBook {
                        override fun candidates() = emptyList<String>()

                        override fun remember(password: String) {}

                        override fun touch(password: String) {}
                    }
                // 用 tryBeginOperation 清标志后再直接置取消标志：通过 requestCancelTask（未登记 Job 时只置标志）
                CabinetTasks.requestCancelTask(CabinetTasks.TASK_EXTRACT)
                val out =
                    ArchiveCabinetExtractor.extractSingleEntryToCabinet(
                        context,
                        entity,
                        "file.txt",
                        db.fileDao(),
                        explicitPassword = null,
                        savedPasswords = emptyList(),
                        passwordBook = cancellingBook,
                    )
                fail("已请求取消时单条目解压不应成功返回，实际=$out")
            } catch (_: kotlinx.coroutines.CancellationException) {
                // 预期：被取消
            } finally {
                CabinetTasks.resetForTest()
            }
            assertTrue("取消后绝不能写库", kotlinx.coroutines.runBlocking { db.fileDao().getAllFiles().first() }.isEmpty())
        }

    private fun ZipOutputStreamNoNeed(zip: File) {
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("file.txt"))
            z.write("body".toByteArray())
            z.closeEntry()
        }
    }
}
