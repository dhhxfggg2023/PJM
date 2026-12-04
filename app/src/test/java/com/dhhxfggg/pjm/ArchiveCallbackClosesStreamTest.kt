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
 * 解压回调**关闭传入流**是正常用法，不能因此让解包失败。
 *
 * 回归目标（我在加 CRC 校验时引入的严重回归）：
 * 为了校验 CRC，onEntry 返回后要把剩余字节读干再比对。但消费方
 * （CabinetManager.digestFileToEntity）会在 finally 里关闭传入流，
 * 于是 drain 读到的是已关闭的流，抛 IOException("Stream closed")，
 * 整个压缩包被判定 FAILED —— zip 自动解包 100% 失效，且每个包都记一次失败。
 *
 * 修复方式：交给回调的流包一层「禁止关闭」的 wrapper（与 CryptoUtils 解密容器时一致），
 * 真正的关闭由外层 use 负责。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchiveCallbackClosesStreamTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun buildZip(entries: Map<String, ByteArray>): File {
        val f = File(context.cacheDir, "close_" + System.nanoTime() + ".zip")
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
    fun callbackClosingStreamMustNotBreakExtraction() {
        val f = buildZip(linkedMapOf("a.txt" to ByteArray(512) { 'A'.code.toByte() }, "b.txt" to ByteArray(512) { 'B'.code.toByte() }))

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(f)) { _, input ->
                    // 模拟 CabinetManager.digestFileToEntity：读完后在 finally 里关闭传入流
                    input.readBytes()
                    input.close()
                }
            }

        assertEquals(
            "回调关闭传入流是正常用法（digestFileToEntity 就这么做）。" +
                "交给回调的流必须是「禁止关闭」包装，否则 CRC drain 读到已关闭的流，" +
                "整个 zip 解包失败 —— 自动解包功能会 100% 失效。",
            ExtractOutcome.EXTRACTED,
            outcome,
        )
    }

    @Test
    fun callbackClosingStreamStillDetectsCorruption() {
        // 关闭流不能让 CRC 校验失效：损坏包仍必须被判失败。
        val f = File(context.cacheDir, "corrupt_" + System.nanoTime() + ".zip")
        val payload = ByteArray(512) { 'C'.code.toByte() }
        ZipOutputStream(f.outputStream()).use { zos ->
            zos.putNextEntry(
                ZipEntry("c.txt").apply {
                    method = ZipEntry.STORED
                    size = payload.size.toLong()
                    compressedSize = payload.size.toLong()
                    crc =
                        java.util.zip
                            .CRC32()
                            .apply { update(payload) }
                            .value
                },
            )
            zos.write(payload)
            zos.closeEntry()
        }
        val all = f.readBytes()
        // 篡改数据区中间的一个字节，中央目录不动
        all[all.size / 2] = 'X'.code.toByte()
        f.writeBytes(all)

        val outcome =
            runBlocking {
                SevenZipUtils.extractArchive(context, Uri.fromFile(f)) { _, input ->
                    input.readBytes()
                    input.close()
                }
            }
        assertEquals("关闭流不得让 CRC 校验失效", ExtractOutcome.FAILED, outcome)
    }
}
