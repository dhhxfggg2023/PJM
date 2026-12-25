package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.ZipCharsetProbe
import org.apache.commons.compress.archivers.zip.GeneralPurposeBit
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.archivers.zip.ZipMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.CRC32

/**
 * 纯 JVM ZIP 编码探测测试（直接计入 JaCoCo 行覆盖，不经 Robolectric 改写）。
 *
 * 所有条目都先真实写入 ZIP 文件再读回，确保 `rawName` 非空且来自中央目录真实字节——
 * 手工 `ZipArchiveEntry(name)` 构造的 entry `rawName` 为 null，会让测试空转。
 */
class ZipCharsetProbeTest {
    @Test
    fun needsPasswordScansCentralDirectory() {
        val plain = writeZipWithEntries(listOf(Triple("payload.txt", null, false)))
        try {
            ZipFile.builder().setFile(plain).get().use { zip ->
                assertFalse(ZipCharsetProbe.needsPassword(zip))
                assertEquals("payload.txt", ZipCharsetProbe.displayName(zip.entries.nextElement()))
            }
        } finally {
            plain.delete()
        }
        // commons-compress ZipArchiveOutputStream 不支持写加密条目；改用 zip4j 真实写出加密 zip，
        // 再用 commons-compress ZipFile 读中央目录验证 needsPassword == true。
        val encrypted = File.createTempFile("zip-probe-enc-", ".zip")
        encrypted.delete()
        net.lingala.zip4j.ZipFile(encrypted, "pw123456".toCharArray()).use { z ->
            val params =
                net.lingala.zip4j.model.ZipParameters().apply {
                    fileNameInZip = "secret.txt"
                    isEncryptFiles = true
                    encryptionMethod = net.lingala.zip4j.model.enums.EncryptionMethod.ZIP_STANDARD
                }
            z.addStream(java.io.ByteArrayInputStream("secret body".toByteArray()), params)
        }
        try {
            ZipFile.builder().setFile(encrypted).get().use { zip ->
                assertTrue("中央目录带加密标志时 needsPassword 必须为 true", ZipCharsetProbe.needsPassword(zip))
            }
        } finally {
            encrypted.delete()
        }
    }

    @Test
    fun detectsEncryptionFlagAndDirectoryExclusion() {
        val encryptedEntry = ZipArchiveEntry("a.txt")
        encryptedEntry.generalPurposeBit = GeneralPurposeBit.parse(byteArrayOf(0x01, 0x00), 0)
        assertTrue(ZipCharsetProbe.hasEncryptionFlag(encryptedEntry))

        val dirEntry = ZipArchiveEntry("dir/")
        dirEntry.generalPurposeBit = GeneralPurposeBit.parse(byteArrayOf(0x01, 0x00), 0)
        assertFalse("目录条目不参与加密判定", ZipCharsetProbe.hasEncryptionFlag(dirEntry))

        val normal = ZipArchiveEntry("b.txt")
        normal.generalPurposeBit = GeneralPurposeBit.parse(byteArrayOf(0x00, 0x00), 0)
        assertFalse(ZipCharsetProbe.hasEncryptionFlag(normal))
    }

    @Test
    fun pureGbkAndUnflaggedUtf8NamesAreDecodedFromRealRawBytes() {
        // 1) 纯 GBK 字节，无 UTF-8 标志、无 0x7075 字段：必须命中 GBK 解码分支
        val gbkZip = writeZipWithEntries(listOf(Triple("中文目录/说明.txt", null, false)), forceGbkNoFlag = true)
        // 2) UTF-8 字节但未置 bit 11（模拟 Linux Info-ZIP）：严格 UTF-8 优先，绝不能按 GBK 解出「涓」
        val unflaggedUtf8Zip = writeRawNameZip("中文目录/说明.txt", "中文目录/说明.txt".toByteArray(Charsets.UTF_8), utf8Flag = false)
        try {
            ZipFile.builder().setFile(gbkZip).setUseUnicodeExtraFields(false).get().use { z ->
                val e = z.entries.nextElement()
                assertTrue("测试前提：rawName 必须是真实非空 GBK 字节", e.rawName != null && e.rawName.isNotEmpty())
                assertEquals("中文目录/说明.txt", ZipCharsetProbe.displayName(e))
            }
            ZipFile.builder().setFile(unflaggedUtf8Zip).setUseUnicodeExtraFields(false).get().use { z ->
                val e = z.entries.nextElement()
                assertFalse("测试前提：不得带 UTF-8 标志", ZipCharsetProbe.hasUtf8Flag(e))
                assertEquals("未置 bit 11 的 UTF-8 名也必须还原为正确汉字", "中文目录/说明.txt", ZipCharsetProbe.displayName(e))
            }
        } finally {
            gbkZip.delete()
            unflaggedUtf8Zip.delete()
        }
    }

    @Test
    fun unicodePathExtraFieldRequiresMatchingCrc() {
        val raw = "中文.txt".toByteArray(Charset.forName("GBK"))
        val utf8 = "UTF8名.txt".toByteArray(Charsets.UTF_8)

        // CRC 正确：信任 0x7075
        val goodField = unicodePathField(utf8, raw)
        assertEquals("UTF8名.txt", ZipCharsetProbe.displayNameFromRaw(raw, false, listOf(goodField)))

        // CRC 故意改错：必须忽略 0x7075 回退解码
        val badData = goodField.data.copyOf()
        badData[1] = (badData[1].toInt() xor 0x7F).toByte()
        val badField = ZipCharsetProbe.ExtraRecord(0x7075L, badData)
        assertEquals("中文.txt", ZipCharsetProbe.displayNameFromRaw(raw, false, listOf(badField)))

        // version != 1：忽略
        val badVer = goodField.data.copyOf().also { it[0] = 2 }
        assertNull(ZipCharsetProbe.unicodeNameIfCrcMatches(badVer, raw))

        // EFS UTF-8 标志优先于 0x7075
        assertEquals("中文.txt", ZipCharsetProbe.displayNameFromRaw("中文.txt".toByteArray(Charsets.UTF_8), true, listOf(badField)))
    }

    private fun unicodePathField(
        utf8Name: ByteArray,
        rawName: ByteArray,
    ): ZipCharsetProbe.ExtraRecord {
        val crc = CRC32()
        crc.update(rawName)
        val v = crc.value
        val body = byteArrayOf(1, v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte()) + utf8Name
        return ZipCharsetProbe.ExtraRecord(0x7075L, body)
    }

    private fun writeZipWithEntries(
        items: List<Triple<String, String?, Boolean>>,
        forceGbkNoFlag: Boolean = false,
    ): File {
        val file = File.createTempFile("zip-probe-", ".zip")
        val zos =
            ZipArchiveOutputStream(file.outputStream()).apply {
                if (forceGbkNoFlag) {
                    encoding = "GBK"
                }
            }
        zos.use { out ->
            for ((name, password, _) in items) {
                val entry = ZipArchiveEntry(name)
                entry.method = ZipMethod.STORED.code
                val content = "content-$name".toByteArray()
                entry.size = content.size.toLong()
                entry.compressedSize = content.size.toLong()
                val crc = CRC32()
                crc.update(content)
                entry.crc = crc.value
                if (password != null) {
                    entry.generalPurposeBit = GeneralPurposeBit.parse(byteArrayOf(0x01, 0x00), 0)
                }
                out.putArchiveEntry(entry)
                out.write(content)
                out.closeArchiveEntry()
            }
        }
        return file
    }

    /** 手工写入精确原始文件名字节（用于构造「UTF-8 字节但未置 bit 11」场景） */
    private fun writeRawNameZip(
        label: String,
        rawNameBytes: ByteArray,
        utf8Flag: Boolean,
    ): File {
        val file = File.createTempFile("raw-zip-", ".zip")
        val bos = ByteArrayOutputStream()
        val content = "abc".toByteArray()
        val crc = CRC32().apply { update(content) }.value
        val flags = if (utf8Flag) 0x0800 else 0

        fun writeU16(v: Int) = bos.write(byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte()))

        fun writeU32(v: Long) =
            bos.write(
                byteArrayOf(
                    (v and 0xFF).toByte(),
                    ((v ushr 8) and 0xFF).toByte(),
                    ((v ushr 16) and 0xFF).toByte(),
                    ((v ushr 24) and 0xFF).toByte(),
                ),
            )

        // Local file header
        writeU32(0x04034b50)
        writeU16(20)
        writeU16(flags)
        writeU16(0) // STORED
        writeU16(0)
        writeU16(0)
        writeU32(crc)
        writeU32(content.size.toLong())
        writeU32(content.size.toLong())
        writeU16(rawNameBytes.size)
        writeU16(0)
        bos.write(rawNameBytes)
        bos.write(content)
        val cdOffset = bos.size()
        // Central directory
        writeU32(0x02014b50)
        writeU16(20)
        writeU16(20)
        writeU16(flags)
        writeU16(0)
        writeU16(0)
        writeU16(0)
        writeU32(crc)
        writeU32(content.size.toLong())
        writeU32(content.size.toLong())
        writeU16(rawNameBytes.size)
        writeU16(0)
        writeU16(0)
        writeU16(0)
        writeU16(0)
        writeU32(0)
        writeU32(0)
        bos.write(rawNameBytes)
        val cdSize = bos.size() - cdOffset
        writeU32(0x06054b50)
        writeU16(0)
        writeU16(0)
        writeU16(1)
        writeU16(1)
        writeU32(cdSize.toLong())
        writeU32(cdOffset.toLong())
        writeU16(0)
        file.writeBytes(bos.toByteArray())
        return file
    }
}
