package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveIngestionRunner
import com.dhhxfggg.pjm.domain.util.ArchivePasswordBook
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset

/**
 * 压缩包密码与中文名回归（密码本用 FakePasswordBook 注入，JVM 下绝不空转）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchivePasswordAndCharsetTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class InMemoryBook(
        private val items: List<String>,
    ) : ArchivePasswordBook {
        override fun candidates(): List<String> = items

        override fun remember(password: String) {}

        override fun touch(password: String) {}
    }

    private fun writePlainZipNamed(
        name: String,
        entryName: String,
        nameBytes: ByteArray,
        utf8Flag: Boolean,
        extraField: ByteArray = byteArrayOf(),
    ): File {
        val dir = File(context.cacheDir, "pwd-charset-" + System.nanoTime()).apply { mkdirs() }
        val file = File(dir, name)
        val body = "hello archive, enough bytes".toByteArray()
        val flag = if (utf8Flag) 0x0800 else 0
        val crcValue =
            java.util.zip
                .CRC32()
                .apply { update(body) }
                .value
                .toInt()

        fun u16(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte())

        fun u32(v: Long) =
            byteArrayOf(
                v.toByte(),
                (v ushr 8).toByte(),
                (v ushr 16).toByte(),
                (v ushr 24).toByte(),
            )

        val local = java.io.ByteArrayOutputStream()
        local.apply {
            write(u32(0x04034b50))
            write(u16(20))
            write(u16(flag))
            write(u16(0))
            write(u16(0))
            write(u16(0))
            write(u32(crcValue.toLong()))
            write(u32(body.size.toLong()))
            write(u32(body.size.toLong()))
            write(u16(nameBytes.size))
            write(u16(extraField.size))
            write(nameBytes)
            write(extraField)
            write(body)
        }
        val cdOffset = local.size()
        val cd = java.io.ByteArrayOutputStream()
        cd.apply {
            write(u32(0x02014b50))
            write(u16(20))
            write(u16(20))
            write(u16(flag))
            write(u16(0))
            write(u16(0))
            write(u16(0))
            write(u32(crcValue.toLong()))
            write(u32(body.size.toLong()))
            write(u32(body.size.toLong()))
            write(u16(nameBytes.size))
            write(u16(extraField.size))
            write(u16(0))
            write(u16(0))
            write(u16(0))
            write(u32(0))
            write(u32(0))
            write(nameBytes)
            write(extraField)
        }
        val cdBytes = cd.toByteArray()
        val eocd = java.io.ByteArrayOutputStream()
        eocd.apply {
            write(u32(0x06054b50))
            write(u16(0))
            write(u16(0))
            write(u16(1))
            write(u16(1))
            write(u32(cdBytes.size.toLong()))
            write(u32(cdOffset.toLong()))
            write(u16(0))
        }
        file.writeBytes(local.toByteArray() + cdBytes + eocd.toByteArray())
        return file
    }

    private fun unicodePathExtra(
        rawBytes: ByteArray,
        utf8Name: String,
    ): ByteArray {
        val crc =
            java.util.zip
                .CRC32()
                .apply { update(rawBytes) }
                .value
                .toInt()
        val unicodeBytes = utf8Name.toByteArray(Charsets.UTF_8)
        val extraLen = 5 + unicodeBytes.size
        return byteArrayOf(0x75, 0x70, extraLen.toByte(), (extraLen ushr 8).toByte(), 1) +
            byteArrayOf(crc.toByte(), (crc ushr 8).toByte(), (crc ushr 16).toByte(), (crc ushr 24).toByte()) +
            unicodeBytes
    }

    @Test
    fun plainZipWithSavedPasswordInStoreNeverReportsAutoPassword() =
        runBlocking {
            // FakePasswordBook 真的预置了密码：若生产代码改成「先试密码本」，这里立刻变红
            val book = InMemoryBook(listOf("savedpass"))
            val zip = writePlainZipNamed("plain.zip", "payload.txt", "payload.txt".toByteArray(), utf8Flag = true)
            var autoUsed: String? = null
            val outcome =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = zip,
                    displayName = zip.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = null,
                    onAutoPassword = { autoUsed = it },
                    onEntry = { _, input -> input.readBytes() },
                    passwordBook = book,
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("无密码包绝不触发自动密码记录", null, autoUsed)
        }

    @Test
    fun encryptedZipWithoutPasswordThrowsEncryptedArchiveException() =
        runBlocking {
            val zip = File(File(context.cacheDir, "enc-${System.nanoTime()}").apply { mkdirs() }, "secret.zip")
            ZipFile(zip, "topsecret".toCharArray()).use { z ->
                val params =
                    ZipParameters().apply {
                        fileNameInZip = "payload.txt"
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.ZIP_STANDARD
                    }
                z.addStream(ByteArrayInputStream("hello archive, enough bytes".toByteArray()), params)
            }
            try {
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = zip,
                    displayName = zip.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = null,
                    onAutoPassword = {},
                    onEntry = { _, _ -> },
                    passwordBook = InMemoryBook(emptyList()),
                )
                fail("缺密码必须抛 EncryptedArchiveException 让上层弹密码框")
            } catch (e: SevenZipUtils.EncryptedArchiveException) {
                assertEquals(zip.name, e.fileName)
            }
        }

    @Test
    fun pureGbkZipWithoutExtraFieldIsDecodedViaGbkBranch() =
        runBlocking {
            // 不写 0x7075 额外字段：强制走 displayName 的纯 GBK 解码分支
            val zip = writePlainZipNamed("gbk-pure.zip", "中文目录/说明.txt", "中文目录/说明.txt".toByteArray(Charset.forName("GBK")), utf8Flag = false)
            val names = mutableListOf<String>()
            val outcome =
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(zip),
                    password = null,
                ) { name, input ->
                    names.add(name)
                    input.readBytes()
                }
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("中文目录/说明.txt", names.single())
        }

    @Test
    fun unicodePathExtraWithBadCrcIsIgnoredAndFallsBackToGbk() =
        runBlocking {
            val gbk = "中文目录/说明.txt".toByteArray(Charset.forName("GBK"))
            val extra = unicodePathExtra(gbk, "伪造名.txt")
            // 把 CRC 的最低字节改坏
            extra[5] = (extra[5].toInt() xor 0xFF).toByte()
            val zip = writePlainZipNamed("gbk-badcrc.zip", "中文目录/说明.txt", gbk, utf8Flag = false, extraField = extra)
            val names = mutableListOf<String>()
            val outcome =
                SevenZipUtils.extractArchive(
                    context = context,
                    uri = Uri.fromFile(zip),
                    password = null,
                ) { name, input ->
                    names.add(name)
                    input.readBytes()
                }
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("CRC 不匹配时绝不能被伪造的 0x7075 覆盖文件名", "中文目录/说明.txt", names.single())
        }
}
