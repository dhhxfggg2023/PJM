package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import com.dhhxfggg.pjm.domain.util.SevenZipUtils.ExtractOutcome
import kotlinx.coroutines.runBlocking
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
 * 解压通道的端到端归类测试（覆盖 [SevenZipUtils.extractArchive] 真实调用点）。
 *
 * 回归目标：**截断的压缩包曾被当成「不是压缩包」**，调用方于是把已解出的半成品回滚、
 * 改为按普通文件入库，且失败计数不增加 —— 用户看到"全部成功"，
 * 库里却是一个永远打不开的坏包。
 *
 * 这里构造一个「能正常解出前两个条目、随后数据被截断」的 zip，
 * 断言它被判为 FAILED（而不是 NOT_AN_ARCHIVE）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveTruncationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun buildZip(
        entries: Map<String, ByteArray>,
        truncateTo: Int? = null,
    ): File {
        val f = File(context.cacheDir, "sample_" + System.nanoTime() + ".zip")
        ZipOutputStream(f.outputStream()).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        if (truncateTo != null) {
            val all = f.readBytes()
            f.writeBytes(all.copyOf(truncateTo))
        }
        return f
    }

    private fun extract(
        file: File,
        onEntry: suspend (String, java.io.InputStream) -> Unit = { _, _ -> },
    ): ExtractOutcome =
        runBlocking {
            SevenZipUtils.extractArchive(
                context = context,
                uri = Uri.fromFile(file),
                onEntry = onEntry,
            )
        }

    @Test
    fun healthyZipIsExtracted() {
        val f = buildZip(mapOf("a.txt" to "AAA".toByteArray(), "b.txt" to "BBB".toByteArray()))
        val names = mutableListOf<String>()
        val outcome =
            extract(f) { name, input ->
                names.add(name)
                input.readBytes()
            }
        assertEquals(ExtractOutcome.EXTRACTED, outcome)
        assertEquals(setOf("a.txt", "b.txt"), names.toSet())
    }

    @Test
    fun nonArchiveContentFallsBackToPlainFile() {
        // 名字像 zip、内容其实是纯文本：一个条目都解不出来，应允许回退普通入库。
        val f = File(context.cacheDir, "fake_" + System.nanoTime() + ".zip")
        f.writeBytes("this is definitely not a zip file".toByteArray())
        assertEquals(ExtractOutcome.NOT_AN_ARCHIVE, extract(f))
    }

    /**
     * 用 STORED（完全不压缩）写 zip：条目数据在文件里是原样字节，
     * 篡改其中任意一个字节都能确定性地触发 CRC 校验失败，
     * 从而复现「解出过内容之后才失败」的真实形态。
     */
    private fun buildStoredZip(entries: Map<String, ByteArray>): File {
        val f = File(context.cacheDir, "stored_" + System.nanoTime() + ".zip")
        ZipOutputStream(f.outputStream()).use { zos ->
            for ((name, bytes) in entries) {
                val crc =
                    java.util.zip
                        .CRC32()
                        .apply { update(bytes) }
                        .value
                val entry =
                    ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = bytes.size.toLong()
                        this.crc = crc
                    }
                zos.putNextEntry(entry)
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return f
    }

    @Test
    fun corruptEntryDataAfterPartialExtraction_isAFailure() {
        val marker = "SECOND_ENTRY_MARKER".toByteArray()
        val second = marker + ByteArray(512) { 'B'.code.toByte() }
        val f = buildStoredZip(linkedMapOf("a.txt" to ByteArray(64) { 'A'.code.toByte() }, "b.txt" to second))

        // 篡改第二个条目的数据区：把独有的标记串改掉，CRC 立刻对不上。
        // 中央目录不受影响，所以压缩包仍能被正常打开，第一个条目也能正常解出；
        // 只有读到第二个条目时才失败 —— 正是「解压到一半失败」。
        val all = f.readBytes()
        val at = indexOf(all, marker)
        assertTrue("前提：必须能在文件里定位到第二个条目的数据", at >= 0)
        all[at] = 'X'.code.toByte()
        f.writeBytes(all)

        var extracted = 0
        val outcome =
            extract(f) { _, input ->
                input.readBytes()
                extracted++
            }

        assertTrue("前提：这个坏包必须确实解出过内容，否则测不到目标分支", extracted > 0)
        assertEquals(
            "已经解出过条目的损坏包是「解压中途失败」，绝不能降级成「不是压缩包」。" +
                "旧实现会让它按普通文件入库、失败数为 0，坏包在库里永远打不开。",
            ExtractOutcome.FAILED,
            outcome,
        )
    }

    private fun indexOf(
        haystack: ByteArray,
        needle: ByteArray,
    ): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
