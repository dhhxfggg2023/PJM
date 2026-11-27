package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import com.dhhxfggg.pjm.domain.util.SevenZipUtils.ExtractOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 尾部截断的 zip（下载不完整 / 传输中断）必须报「解压失败」，绝不能回退成普通文件。
 *
 * 回归目标（我在修「解压失败被降级」时引入的回归）：
 * commons-compress 1.27 的 ZipFile 在构造阶段就把「EOCD 损坏」和「压根不是 zip」
 * 统一包成同一条 IOException("Error reading Zip content from null")。
 * 我最初按异常措辞把这条消息判成「不是压缩包」，于是：
 *   - 截断包 → 一个条目都没解出来 → NOT_AN_ARCHIVE → 调用方回滚并按普通文件入库、失败数不加；
 *   - 比改动前更糟（改动前至少会报失败）。
 * 修复方式：改用文件头魔数判断「它到底是不是压缩包」，与异常措辞解耦。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveTruncatedEocdTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun buildZip(entries: Map<String, ByteArray>): File {
        val f = File(context.cacheDir, "eocd_" + System.nanoTime() + ".zip")
        ZipOutputStream(f.outputStream()).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return f
    }

    @Test
    fun truncatedEocdIsReportedAsFailure() {
        val f = buildZip(linkedMapOf("a.txt" to ByteArray(2000) { 'A'.code.toByte() }, "b.txt" to ByteArray(2000) { 'B'.code.toByte() }))
        val all = f.readBytes()
        // 砍掉尾部（含 EOCD）：这是「下载/传输被中断」最常见的样子。
        f.writeBytes(all.copyOf(all.size * 2 / 3))

        val outcome = runBlocking { SevenZipUtils.extractArchive(context, Uri.fromFile(f)) { _, input -> input.readBytes() } }

        assertEquals(
            "截断的 zip 仍然是 zip（魔数命中），必须报「解压失败」并计入失败数；" +
                "若降级成 NOT_AN_ARCHIVE，坏包会被当成普通文件成功入库，用户以为一切正常。",
            ExtractOutcome.FAILED,
            outcome,
        )
    }

    @Test
    fun plainTextRenamedToZipStillFallsBack() {
        // 反面：内容是纯文本（魔数不命中），一个条目都没解出来，应允许回退普通入库。
        val f = File(context.cacheDir, "notzip_" + System.nanoTime() + ".zip")
        f.writeBytes("this is definitely not a zip file".toByteArray())
        val outcome = runBlocking { SevenZipUtils.extractArchive(context, Uri.fromFile(f)) { _, input -> input.readBytes() } }
        assertEquals(ExtractOutcome.NOT_AN_ARCHIVE, outcome)
    }

    @Test
    fun emptyZipIsExtracted() {
        val f = buildZip(emptyMap())
        val outcome = runBlocking { SevenZipUtils.extractArchive(context, Uri.fromFile(f)) { _, input -> input.readBytes() } }
        assertEquals("空压缩包是合法输入，不该报错", ExtractOutcome.EXTRACTED, outcome)
    }
}
