package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveIngestionRunner
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files

/**
 * 压缩包密码与中文名回归：明文包不误报「使用了保存的密码」；
 * 加密包缺密码时不返回成功；GBK 名字能正确还原。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchivePasswordAndCharsetTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("pjm-archive-pwd-").toFile()
        clearPasswords()
    }

    @After
    fun tearDown() {
        clearPasswords()
        tempRoot.deleteRecursively()
    }

    private fun clearPasswords() {
        val prefs = context.applicationContext.getSharedPreferences("archive_password_store", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    private fun writeZip(
        name: String,
        password: String? = null,
        gbkName: Boolean = false,
    ): File {
        val file = File(tempRoot, name)
        val entryName = if (gbkName) "中文目录/说明.txt" else "payload.txt"
        val body = "hello archive, enough bytes".toByteArray()
        // 手写最小 ZIP（STORED）：精确控制 GBK 文件名与 UTF-8 标志位，不受库编码转换影响
        val nameBytes = entryName.toByteArray(if (gbkName) Charset.forName("GBK") else Charsets.UTF_8)
        val extra =
            if (gbkName) {
                val extraCrc = java.util.zip.CRC32()
                extraCrc.update(nameBytes)
                val crc = extraCrc.value.toInt()
                val unicodeBytes = entryName.toByteArray(Charsets.UTF_8)
                val extraLen = 5 + unicodeBytes.size
                byteArrayOf(0x75, 0x70, extraLen.toByte(), (extraLen ushr 8).toByte(), 1) +
                    byteArrayOf(crc.toByte(), (crc ushr 8).toByte(), (crc ushr 16).toByte(), (crc ushr 24).toByte()) +
                    unicodeBytes
            } else {
                byteArrayOf()
            }
        val flag = if (gbkName) 0 else 0x0800
        val crc = java.util.zip.CRC32()
        crc.update(body)
        val crcValue = crc.value.toInt()

        fun u16(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte())

        fun u32(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())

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
            write(u16(extra.size))
            write(nameBytes)
            write(extra)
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
            write(u16(extra.size))
            write(u16(0))
            write(u16(0))
            write(u16(0))
            write(u16(0))
            write(u32(0))
            write(u32(0))
            write(nameBytes)
            write(extra)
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

    @Test
    fun plainZipWithSavedPasswordDoesNotReportAutoPassword() =
        runBlocking {
            ArchivePasswordStore.remember(context, "savedpass")
            val zip = writeZip("plain.zip")
            var autoUsed: String? = null
            val outcome =
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = zip,
                    displayName = zip.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = null,
                    onAutoPassword = { autoUsed = it },
                    onEntry = { _, _ -> },
                )
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("无密码包绝不触发自动密码记录", null, autoUsed)
        }

    @Test
    fun encryptedZipWithoutPasswordThrowsEncryptedArchiveException() =
        runBlocking {
            val zip = File(tempRoot, "secret.zip")
            ZipFile(zip, "topsecret".toCharArray()).use { z ->
                val params =
                    ZipParameters().apply {
                        fileNameInZip = "payload.txt"
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.ZIP_STANDARD
                    }
                z.addStream(ByteArrayInputStream("hello archive, enough bytes".toByteArray()), params)
            }
            var thrown: SevenZipUtils.EncryptedArchiveException? = null
            try {
                ArchiveIngestionRunner.extractWithRememberedPassword(
                    context = context,
                    file = zip,
                    displayName = zip.name,
                    format = SevenZipUtils.ArchiveFormat.ZIP,
                    explicitPassword = null,
                    onAutoPassword = {},
                    onEntry = { _, _ -> },
                )
            } catch (e: SevenZipUtils.EncryptedArchiveException) {
                thrown = e
            }
            assertEquals("缺密码必须弹出密码框并阻止入库", zip.name, thrown?.fileName)
        }

    @Test
    fun gbkNamedZipEntriesAreDecodedCorrectly() =
        runBlocking {
            val zip = writeZip("gbk.zip", gbkName = true)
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
}
