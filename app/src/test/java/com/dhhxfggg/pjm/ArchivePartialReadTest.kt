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
 * CRC 校验不能只覆盖「调用方读过的那段字节」。
 *
 * 回归目标：给 extractZip 加逐条目 CRC 校验时，若调用方（onEntry）只读了流的一部分就返回，
 * CRC 仅覆盖已读部分，**正常文件会被误判成已损坏**，整包按 FAILED 上报 ——
 * 这是修复「坏数据静默入库」时最容易顺带引入的反向缺陷。
 * 正确做法是比对前先把剩余字节读完。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchivePartialReadTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun buildZip(entries: Map<String, ByteArray>): File {
        val f = File(context.cacheDir, "partial_" + System.nanoTime() + ".zip")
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
    fun partialReadOfHealthyEntryIsNotReportedAsCorrupt() {
        val big = ByteArray(8192) { 'Q'.code.toByte() }
        val f = buildZip(linkedMapOf("big.bin" to big, "small.txt" to "hello".toByteArray()))

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(f)) { _, input ->
                    // 只读 16 字节就返回：模拟「只看文件头判断类型」这类调用方。
                    val head = ByteArray(16)
                    input.read(head)
                    head.size
                }
            }

        assertEquals(
            "调用方只读了部分字节时，剩余数据也必须计入 CRC；" +
                "否则完好的压缩包会被误判为「数据已损坏」，用户的正常文件直接入库失败。",
            ExtractOutcome.EXTRACTED,
            outcome,
        )
    }
}
