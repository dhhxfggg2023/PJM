package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 压缩包格式按魔数优先判定：改名/错后缀/无扩展名的临时文件也能走对通道。
 *
 * 回归点：此前解压、浏览、密码探针都按文件扩展名选 7z/RAR/ZIP 通道，
 * 一个被改名成 .zip 的 7z（或物化后没有扩展名的临时文件）会被当 ZIP 打开而必失败。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveMagicFormatTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun build7z(
        name: String,
        entryName: String,
        body: String,
    ): File {
        val dir = File(context.cacheDir, "magic_" + System.nanoTime()).apply { mkdirs() }
        val file = File(dir, name)
        SevenZOutputFile(file).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val bytes = body.toByteArray()
            out.putArchiveEntry(
                SevenZArchiveEntry().apply {
                    this.name = entryName
                    setSize(bytes.size.toLong())
                },
            )
            out.write(bytes)
            out.closeArchiveEntry()
        }
        return file
    }

    private fun buildZip(
        name: String,
        entryName: String,
        body: String,
    ): File {
        val dir = File(context.cacheDir, "magiczip_" + System.nanoTime()).apply { mkdirs() }
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { z ->
            z.putNextEntry(ZipEntry(entryName))
            z.write(body.toByteArray())
            z.closeEntry()
        }
        return file
    }

    @Test
    fun sevenZipRenamedToZip_isExtractedAsSevenZip() =
        runBlocking {
            val disguised = build7z("disguised.zip", "payload.txt", "renamed 7z body")
            val extracted = mutableMapOf<String, String>()
            val outcome =
                SevenZipUtils.extractArchive(context, Uri.fromFile(disguised)) { name, input ->
                    extracted[name] = input.readBytes().toString(Charsets.UTF_8)
                }
            assertEquals("魔数是 7z，即使后缀是 .zip 也必须走 7z 通道", SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("renamed 7z body", extracted["payload.txt"])
        }

    @Test
    fun zipRenamedTo7z_isExtractedAsZip() =
        runBlocking {
            val disguised = buildZip("disguised.7z", "payload.txt", "renamed zip body")
            val extracted = mutableMapOf<String, String>()
            val outcome =
                SevenZipUtils.extractArchive(context, Uri.fromFile(disguised)) { name, input ->
                    extracted[name] = input.readBytes().toString(Charsets.UTF_8)
                }
            assertEquals("魔数是 ZIP，即使后缀是 .7z 也必须走 ZIP 通道", SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("renamed zip body", extracted["payload.txt"])
        }

    @Test
    fun archiveBrowserListsRenamedArchivesAndExtensionlessTempFiles() {
        val renamed7z = build7z("renamed_browser.zip", "inside.txt", "x")
        val listing = ArchiveBrowser.list(renamed7z)
        assertTrue("改名为 .zip 的 7z 必须能列出目录，实际=$listing", listing is ArchiveBrowser.Listing.Ok)
        assertTrue((listing as ArchiveBrowser.Listing.Ok).entries.any { it.path == "inside.txt" })

        val extensionless = File(renamed7z.parentFile, "ext_idx_123.tmp_").apply { renamed7z.copyTo(this, overwrite = true) }
        val listing2 = ArchiveBrowser.list(extensionless)
        assertTrue("无扩展名的临时文件也必须按魔数列出，实际=$listing2", listing2 is ArchiveBrowser.Listing.Ok)

        val out = File(renamed7z.parentFile, "extracted.txt")
        assertEquals(
            "无扩展名的临时文件也必须能解出单个条目",
            ArchiveBrowser.ExtractResult.Ok,
            ArchiveBrowser.extractEntry(extensionless, "inside.txt", out),
        )
        assertEquals("x", out.readText())
    }
}
