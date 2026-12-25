package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.ZipCharsetProbe
import org.apache.commons.compress.archivers.zip.GeneralPurposeBit
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

/** 纯 JVM ZIP 编码探测测试：明文/加密标志、UTF-8 与 GBK 文件名还原 */
class ZipCharsetProbeTest {
    @Test
    fun needsPasswordScansCentralDirectory() {
        val file = File.createTempFile("zip-probe-", ".zip")
        try {
            ZipArchiveOutputStream(file.outputStream()).use { zos ->
                val entry = ZipArchiveEntry("payload.txt")
                entry.method = org.apache.commons.compress.archivers.zip.ZipMethod.STORED.code
                entry.size = 4L
                entry.compressedSize = 4L
                val crc = java.util.zip.CRC32()
                crc.update("test".toByteArray())
                entry.crc = crc.value
                zos.putArchiveEntry(entry)
                zos.write("test".toByteArray())
                zos.closeArchiveEntry()
            }
            org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(file).get().use { zip ->
                assertFalse(ZipCharsetProbe.needsPassword(zip))
                val entries = zip.entries
                assertTrue(entries.hasMoreElements())
                val first = entries.nextElement()
                assertTrue(ZipCharsetProbe.hasUtf8Flag(first))
                assertEquals("payload.txt", ZipCharsetProbe.displayName(first))
            }
        } finally {
            file.delete()
        }
    }

    private fun entry(
        name: String,
        utf8: Boolean,
        encrypted: Boolean = false,
        dir: Boolean = false,
    ): ZipArchiveEntry {
        val e = ZipArchiveEntry(name)
        val flags = ByteArray(2)
        if (utf8) flags[1] = 0x08
        if (encrypted) flags[0] = 0x01
        e.generalPurposeBit = GeneralPurposeBit.parse(flags, 0)
        return e
    }

    @Test
    fun detectsEncryptionFlagOnlyOnFiles() {
        assertTrue(ZipCharsetProbe.hasEncryptionFlag(entry("a.txt", utf8 = true, encrypted = true)))
        assertFalse(ZipCharsetProbe.hasEncryptionFlag(entry("a.txt", utf8 = true, encrypted = false)))
        assertFalse(ZipCharsetProbe.hasEncryptionFlag(entry("dir/", utf8 = true, encrypted = true, dir = true)))
    }

    @Test
    fun recognizesUtf8AndGbkNames() {
        val ascii = ZipCharsetProbe.displayName(entry("payload.txt", utf8 = false))
        assertEquals("payload.txt", ascii)
        val utf8 = ZipCharsetProbe.displayName(entry("中文/说明.txt", utf8 = true))
        assertEquals("中文/说明.txt", utf8)
        val gbkEntry = entry("中文目录/说明.txt", utf8 = false)
        assertEquals("中文目录/说明.txt", ZipCharsetProbe.displayName(gbkEntry))
    }

    @Test
    fun validatesUtf8NameDecoding() {
        assertTrue(ZipCharsetProbe.isUtf8Name("中文目录/说明.txt"))
        assertTrue(ZipCharsetProbe.isUtf8Name("payload.txt"))
        // ISO_8859_1 保留 ZIP 原始字节，模拟 libzip 读出的乱码文件名
        // UTF-8 标志未置位时，原始 GBK 字节序列不应被当成合法 UTF-8
        val gbkBytes = "中文目录/说明.txt".toByteArray(Charset.forName("GBK"))
        val garbled = gbkBytes.toString(Charsets.ISO_8859_1)
        assertFalse(ZipCharsetProbe.isUtf8Name(garbled))
        assertTrue(ZipCharsetProbe.isUtf8Name("中文目录/说明.txt".toByteArray(Charsets.UTF_8).toString(Charsets.ISO_8859_1)))
    }
}
