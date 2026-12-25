package com.dhhxfggg.pjm

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.IngestionEngine
import com.dhhxfggg.pjm.domain.util.SettingKeys
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipOutputStream

/**
 * 验证三件事：
 * 1. tar / tar.gz / tar.bz2 / tar.xz / 纯 gz 开启自动解压时能真正解出条目入库（不塞进 others 原包）；
 * 2. `content://` 的压缩包在自动解压路径上**只打开读取 provider 1 次**（密码重试复用本地副本）；
 * 3. 「内容不是压缩包但名字像 .zip」只读本地副本回退，**不二次读 provider**，按普通文件入库。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchiveTarAndSingleReadTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        CabinetTasks.resetForTest()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        runBlocking { SettingsManager(context).updateBooleanSetting(SettingKeys.ARCHIVE_AUTO_EXTRACTION, true) }
    }

    @After
    fun tearDown() {
        runBlocking { SettingsManager(context).updateBooleanSetting(SettingKeys.ARCHIVE_AUTO_EXTRACTION, true) }
        db.close()
        CabinetTasks.resetForTest()
    }

    /** 统计「完整读走内容的流」次数：魔数/大小嗅探只读几个字节不算把整包重读一遍 */
    private fun countingContentUri(
        name: String,
        bytes: ByteArray,
    ): Pair<Uri, AtomicInteger> {
        val uri = Uri.parse("content://tar.test/$name")
        val opens = AtomicInteger(0)
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            var totalRead = 0L
            val raw = ByteArrayInputStream(bytes)
            object : java.io.FilterInputStream(raw) {
                private var countedClosed = false

                override fun read(): Int = super.read().also { if (it >= 0) totalRead++ }

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = super.read(b, off, len).also { if (it > 0) totalRead += it }

                override fun close() {
                    // 嵌套 use 会先关包装流再关原流：用 countedClosed 保证每个底层流只计一次
                    if (!countedClosed) {
                        countedClosed = true
                        if (totalRead >= bytes.size) opens.incrementAndGet()
                        super.close()
                    }
                }
            } as java.io.InputStream
        }
        return uri to opens
    }

    private fun buildTarBytes(): ByteArray {
        val bos = ByteArrayOutputStream()
        TarArchiveOutputStream(bos).use { tar ->
            val body = "inside tar archive body".toByteArray()
            val entry = TarArchiveEntry("docs/readme.txt")
            entry.size = body.size.toLong()
            tar.putArchiveEntry(entry)
            tar.write(body)
            tar.closeArchiveEntry()
        }
        return bos.toByteArray()
    }

    private fun gzipBytes(raw: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GzipCompressorOutputStream(bos).use { it.write(raw) }
        return bos.toByteArray()
    }

    private fun bzip2Bytes(raw: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(bos).use { it.write(raw) }
        return bos.toByteArray()
    }

    private fun xzBytes(raw: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        XZCompressorOutputStream(bos).use { it.write(raw) }
        return bos.toByteArray()
    }

    @Test
    fun tarAndCompressedTarVariantsAreExtractedWithoutStoringArchiveItself() =
        runBlocking {
            val tar = buildTarBytes()
            val cases =
                listOf(
                    Triple("sample.tar", tar, "readme.txt"),
                    Triple("sample.tar.gz", gzipBytes(tar), "readme.txt"),
                    Triple("sample.tgz", gzipBytes(tar), "readme.txt"),
                    Triple("sample.tar.bz2", bzip2Bytes(tar), "readme.txt"),
                    Triple("sample.tar.xz", xzBytes(tar), "readme.txt"),
                )
            for ((fileName, bytes, expectedEntry) in cases) {
                val (uri, opens) = countingContentUri(fileName, bytes)
                val summary = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao())
                assertEquals("$fileName 应成功入库 1 条，failed=${summary.failed}", 1, summary.imported)
                assertEquals("$fileName 不应失败", 0, summary.failed)
                assertEquals("$fileName 的 content:// provider 必须只被读取 1 次", 1, opens.get())
            }
            val allNames =
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .map { it.name }
            assertEquals("解出的 5 个条目都应入库", 5, allNames.size)
            assertTrue("只解出文件本身，实际=$allNames", allNames.all { it == "readme.txt" })
        }

    @Test
    fun plainGzSingleFileIsDecompressedToInnerFile() =
        runBlocking {
            val gz = gzipBytes("single file gz payload".toByteArray())
            val (uri, opens) = countingContentUri("notes.txt.gz", gz)
            val summary = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao())
            assertEquals(1, summary.imported)
            assertEquals(0, summary.failed)
            assertEquals(1, opens.get())
            val names =
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .map { it.name }
            assertEquals(listOf("notes.txt"), names)
        }

    @Test
    fun fakeZipContentDoesNotReopenProviderTwice() =
        runBlocking {
            // 名字是 .zip 但内容只是普通文本（魔数不命中）→ 回退按普通文件原样入库，
            // 但必须直接读本地已物化副本，provider 只读 1 次！
            val fakeBytes = "this is just a text file named zip".toByteArray()
            val (uri, opens) = countingContentUri("renamed.zip", fakeBytes)
            val summary = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao())
            assertEquals(1, summary.imported)
            assertEquals(0, summary.failed)
            assertEquals("假压缩包回退普通入库也绝不能二次开 provider 流", 1, opens.get())
            assertEquals(
                listOf("renamed.zip"),
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .map { it.name },
            )
        }

    @Test
    fun emptyZipIsNotStoredIntoOthersAsPlainFile() =
        runBlocking {
            val bos = ByteArrayOutputStream()
            ZipOutputStream(bos).use { } // 空 zip（0 条目）
            val (uri, opens) = countingContentUri("empty.zip", bos.toByteArray())
            val summary = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao())
            assertEquals(0, summary.failed)
            assertEquals(0, summary.imported)
            assertTrue(
                "空压缩包也不应作为原包塞进「其他」",
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .isEmpty(),
            )
            assertTrue("空压缩包也不列入可删除原件", summary.deletableUris.isEmpty())
            assertEquals(1, opens.get())
        }
}
