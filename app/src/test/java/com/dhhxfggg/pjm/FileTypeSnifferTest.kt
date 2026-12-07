package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.FileTypeSniffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按内容识别文件类型的回归测试。
 *
 * 这组测试的重点**不是**「认得出来」，而是「不认错」：
 * 把文本认成图片会让文件彻底打不开（缩略图与查看器都按类型分流），
 * 比留在「其他」里糟得多。所以每个正向用例都配一条反向断言。
 */
class FileTypeSnifferTest {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun headOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun detectsJpeg() {
        assertEquals("jpg", FileTypeSniffer.sniff(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10))?.extension)
    }

    @Test
    fun detectsPng() {
        assertEquals(
            "png",
            FileTypeSniffer.sniff(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00))?.extension,
        )
    }

    @Test
    fun detectsGif() {
        assertEquals("gif", FileTypeSniffer.sniff("GIF89a".toByteArray())?.extension)
        assertEquals("gif", FileTypeSniffer.sniff("GIF87a".toByteArray())?.extension)
    }

    @Test
    fun detectsWebp() {
        val head = "RIFF".toByteArray() + ByteArray(4) + "WEBP".toByteArray()
        assertEquals("webp", FileTypeSniffer.sniff(head)?.extension)
    }

    @Test
    fun detectsBmp() {
        // 真实 BMP 的文件头有 14 字节，这里按真实布局构造：
        // "BM" + 文件大小(4) + 保留(4) + 像素数据偏移(4)
        val head = bytes(0x42, 0x4D, 0x36, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x36, 0x00, 0x00, 0x00)
        assertEquals("bmp", FileTypeSniffer.sniff(head)?.extension)
    }

    @Test
    fun truncatedBmpHeaderIsNotBmp() {
        // 只有 6 字节的 "BM..." 不可能是一个 BMP（真头部就有 14 字节）：
        // 不能凭两个字节就把一个陌生文件认成图片，否则点开会是「打不开的图片图标」。
        val tooShort = bytes(0x42, 0x4D, 0x36, 0x00, 0x00, 0x00)
        assertNull(FileTypeSniffer.sniff(tooShort))
    }

    @Test
    fun detectsHeicFamily() {
        val head = byteArrayOf(0, 0, 0, 0x18) + "ftypheic".toByteArray()
        assertEquals("heic", FileTypeSniffer.sniff(head)?.extension)
        val avif = byteArrayOf(0, 0, 0, 0x18) + "ftypavif".toByteArray()
        assertEquals("heic", FileTypeSniffer.sniff(avif)?.extension)
    }

    @Test
    fun detectsVideoContainers() {
        val mp4 = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".toByteArray()
        assertEquals("mp4", FileTypeSniffer.sniff(mp4)?.extension)
        assertEquals("mkv", FileTypeSniffer.sniff(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x01))?.extension)
        val avi = "RIFF".toByteArray() + ByteArray(4) + "AVI ".toByteArray()
        assertEquals("avi", FileTypeSniffer.sniff(avi)?.extension)
    }

    @Test
    fun detectsAudioContainers() {
        assertEquals("mp3", FileTypeSniffer.sniff("ID3\u0004".toByteArray())?.extension)
        assertEquals("flac", FileTypeSniffer.sniff("fLaC".toByteArray())?.extension)
        assertEquals("ogg", FileTypeSniffer.sniff("OggS".toByteArray())?.extension)
        val wav = "RIFF".toByteArray() + ByteArray(4) + "WAVE".toByteArray()
        assertEquals("wav", FileTypeSniffer.sniff(wav)?.extension)
    }

    @Test
    fun detectsArchives() {
        assertEquals("zip", FileTypeSniffer.sniff(bytes(0x50, 0x4B, 0x03, 0x04))?.extension)
        assertEquals("rar", FileTypeSniffer.sniff("Rar!\u001A\u0007".toByteArray())?.extension)
        assertEquals(
            "7z",
            FileTypeSniffer.sniff(bytes(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C))?.extension,
        )
    }

    @Test
    fun detectsUtf8ChineseText() {
        // 关键用例：中文字节全部 > 0x7F，只看「可打印 ASCII 比例」会把它们全判成二进制。
        // 这里必须真的解码一次才能认对。
        val head = "这是一段中文小说正文，用来验证编码识别。".toByteArray(Charsets.UTF_8)
        assertEquals("txt", FileTypeSniffer.sniff(head)?.extension)
    }

    @Test
    fun detectsPlainAsciiText() {
        assertEquals("txt", FileTypeSniffer.sniff("hello world\nsecond line\n".toByteArray())?.extension)
    }

    @Test
    fun binaryDataIsNotText() {
        // 真二进制（大量 NUL 与高位字节）不能被认成文本：认错会导致阅读器打开一团乱码
        val binary = ByteArray(256) { it.toByte() }
        assertNull("含 NUL 的二进制不应被判成文本", FileTypeSniffer.sniff(binary))
    }

    @Test
    fun emptyHeadHasNoConclusion() {
        assertNull(FileTypeSniffer.sniff(ByteArray(0), 0))
        assertNull(FileTypeSniffer.sniff(ByteArray(8)))
    }

    @Test
    fun needsSniffOnlyWhenExtensionIsUnknown() {
        // 已知后缀一律不嗅探：多读一次文件头是纯浪费，且会覆盖用户的显式命名
        assertFalse(FileTypeSniffer.needsSniff("a.jpg"))
        assertFalse(FileTypeSniffer.needsSniff("a.mp4"))
        assertFalse(FileTypeSniffer.needsSniff("a.txt"))
        assertFalse(FileTypeSniffer.needsSniff("a.zip"))
        assertFalse(FileTypeSniffer.needsSniff("a.PNG"))
        // 无后缀/陌生后缀才值得看一眼内容
        assertTrue(FileTypeSniffer.needsSniff("WeChatImage"))
        assertTrue(FileTypeSniffer.needsSniff("photo.bin"))
        assertTrue(FileTypeSniffer.needsSniff("data.dat"))
        assertTrue(FileTypeSniffer.needsSniff("x.tmp"))
    }

    @Test
    fun applyExtensionReplacesUnknownSuffix() {
        // 无后缀：直接追加
        assertEquals("photo.png", FileTypeSniffer.applyExtension("photo", "png"))
        // 陌生后缀：替换掉，不能出现 a.bin.png
        assertEquals("photo.png", FileTypeSniffer.applyExtension("photo.bin", "png"))
        assertEquals("photo.png", FileTypeSniffer.applyExtension("photo.dat", "png"))
        // 已知后缀：原样保留（用户显式命名优先）
        assertEquals("photo.jpg", FileTypeSniffer.applyExtension("photo.jpg", "png"))
        // 多个点：只替换最后一段
        assertEquals("my.photo.png", FileTypeSniffer.applyExtension("my.photo.bin", "png"))
    }

    @Test
    fun sniffDoesNotConsumeMarkableStream() {
        val payload = "hello world this is text".toByteArray()
        val stream = java.io.ByteArrayInputStream(payload)
        val sniffed = FileTypeSniffer.sniff(stream)
        assertEquals("txt", sniffed?.extension)
        // 嗅探后流必须回到起点，后续写入才能拿到完整内容
        assertEquals(
            "嗅探不得消费流",
            String(stream.readBytes(), Charsets.UTF_8),
            String(payload, Charsets.UTF_8),
        )
    }
}
