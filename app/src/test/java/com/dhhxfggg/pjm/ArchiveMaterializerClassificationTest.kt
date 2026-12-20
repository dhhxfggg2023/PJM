package com.dhhxfggg.pjm

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * 第三方 content:// 压缩包：解压阶段失败必须报 FAILED，不能降级成 NOT_AN_ARCHIVE。
 *
 * 回归点：物化包装曾用 catch(Exception) 把所有异常吞成 NOT_AN_ARCHIVE，
 * 截断/CRC 损坏的 zip 被调用方按普通文件入库且失败计数不增加。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchiveMaterializerClassificationTest {
    private fun contentUriFor(bytes: ByteArray): Uri {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val uri = Uri.parse("content://pjm.test/archive_${System.nanoTime()}.zip")
        shadowOf(ctx.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        return uri
    }

    @Test
    fun truncatedZipFromContentUri_isReportedAsFailedNotStoredAsPlainFile() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            val src = File(ctx.cacheDir, "good.zip")
            java.util.zip.ZipOutputStream(src.outputStream()).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("a.txt"))
                z.write("hello world".toByteArray())
                z.closeEntry()
            }
            // 截断到一半：本地魔数仍是 PK，但解压必然失败
            val truncated = src.readBytes().copyOf(src.length().toInt() / 2)
            val outcome = SevenZipUtils.extractArchive(ctx, contentUriFor(truncated)) { _, input -> input.readBytes() }
            assertEquals("截断的压缩包必须报 FAILED", SevenZipUtils.ExtractOutcome.FAILED, outcome)
        }

    @Test
    fun completeZipFromContentUri_extractsNormally() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            val src = File(ctx.cacheDir, "good2.zip")
            java.util.zip.ZipOutputStream(src.outputStream()).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("a.txt"))
                z.write("hello world".toByteArray())
                z.closeEntry()
            }
            val extracted = mutableMapOf<String, String>()
            val outcome =
                SevenZipUtils.extractArchive(ctx, contentUriFor(src.readBytes())) { name, input ->
                    extracted[name] = input.readBytes().toString(Charsets.UTF_8)
                }
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("hello world", extracted["a.txt"])
        }

    @Test
    fun corruptContentWithArchiveName_contentAndFilePathsAgree() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            val bogusBytes = ByteArray(64) { 0x41 }
            val bogus = File(ctx.cacheDir, "not_a_zip.zip")
            bogus.writeBytes(bogusBytes)
            val fromContent = SevenZipUtils.extractArchive(ctx, contentUriFor(bogusBytes)) { _, input -> input.readBytes() }
            val fromFile = SevenZipUtils.extractArchive(ctx, Uri.fromFile(bogus)) { _, input -> input.readBytes() }
            // 口径以 extractArchive 的 file:// 路径为准；物化包装只透传，不再把异常吞成别的分类。
            assertEquals("content:// 与 file:// 的分类必须一致", fromFile, fromContent)
            assertTrue("损坏/非压缩内容不能被当成 EXTRACTED", fromContent != SevenZipUtils.ExtractOutcome.EXTRACTED)
        }
}
