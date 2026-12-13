package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.Id3TitleReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * ID3v2 标题解析：系统解析器在合成/裁剪文件上会整体返回 null，
 * 这条自己读字节的路径必须可靠，否则「播放器能看到名字、列表看不到」会复发。
 */
class Id3TitleReaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun syncSafe(n: Int): ByteArray =
        byteArrayOf(
            ((n shr 21) and 0x7F).toByte(),
            ((n shr 14) and 0x7F).toByte(),
            ((n shr 7) and 0x7F).toByte(),
            (n and 0x7F).toByte(),
        )

    /** 造一个带单个 TIT2 帧的 ID3v2.3 头 */
    private fun taggedFile(
        title: String,
        encoding: Byte = 0x03,
    ): File {
        val body = byteArrayOf(encoding) + title.toByteArray(Charsets.UTF_8)
        val frame =
            "TIT2".toByteArray(Charsets.ISO_8859_1) +
                byteArrayOf(
                    ((body.size shr 24) and 0xFF).toByte(),
                    ((body.size shr 16) and 0xFF).toByte(),
                    ((body.size shr 8) and 0xFF).toByte(),
                    (body.size and 0xFF).toByte(),
                    0,
                    0,
                ) +
                body
        val header = "ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 0, 0) + syncSafe(frame.size)
        val file = tmp.newFile("t.mp3")
        file.writeBytes(header + frame)
        return file
    }

    @Test
    fun readsUtf8Title() {
        assertEquals("晴天", Id3TitleReader.readTitle(taggedFile("晴天")))
    }

    @Test
    fun skipsUnknownFramesBeforeTitle() {
        val body = byteArrayOf(0x03) + "晴天".toByteArray(Charsets.UTF_8)
        val tit2 =
            "TIT2".toByteArray(Charsets.ISO_8859_1) +
                byteArrayOf(
                    ((body.size shr 24) and 0xFF).toByte(),
                    ((body.size shr 16) and 0xFF).toByte(),
                    ((body.size shr 8) and 0xFF).toByte(),
                    (body.size and 0xFF).toByte(),
                    0,
                    0,
                ) +
                body
        // 帧长必须按真实正文长度写：写死数字会在正文长度变化后让解析器错位，
        // 表现为「跳过未知帧」这条规则看似失效，实则是夹具本身损坏
        val tpe1Body = byteArrayOf(0x03) + "周杰伦".toByteArray(Charsets.UTF_8)
        val tpe1 =
            "TPE1".toByteArray(Charsets.ISO_8859_1) +
                byteArrayOf(
                    ((tpe1Body.size shr 24) and 0xFF).toByte(),
                    ((tpe1Body.size shr 16) and 0xFF).toByte(),
                    ((tpe1Body.size shr 8) and 0xFF).toByte(),
                    (tpe1Body.size and 0xFF).toByte(),
                    0,
                    0,
                ) +
                tpe1Body
        val payload = tpe1 + tit2
        val header = "ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 0, 0) + syncSafe(payload.size)
        val file = tmp.newFile("order.mp3")
        file.writeBytes(header + payload)
        assertEquals("晴天", Id3TitleReader.readTitle(file))
    }

    /**
     * v2.4 的帧长是 syncsafe（每字节只用低 7 位），不是普通大端。
     *
     * 正文补到 200 字节时两种读法会得到 200 与 328：按大端解会跨过帧尾、
     * 越界放弃，表现就是「标题在文件里、列表却显示文件名」。
     */
    @Test
    fun readsId3v24TitleWithSyncsafeFrameSize() {
        val title = "这是一个很长很长的标题，用来验证 v2.4 的帧长必须按 syncsafe 解码"
        val body = (byteArrayOf(0x03) + title.toByteArray(Charsets.UTF_8)).copyOf(200)
        val frame =
            "TIT2".toByteArray(Charsets.ISO_8859_1) +
                syncSafe(body.size) +
                byteArrayOf(0, 0) +
                body
        // 标签头也按 v2.4 写：主版本号 4
        val header = "ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(4, 0, 0) + syncSafe(frame.size)
        val file = tmp.newFile("v24.mp3")
        file.writeBytes(header + frame)

        assertEquals(title, Id3TitleReader.readTitle(file))
    }

    @Test
    fun returnsNullWhenNoId3Header() {
        val file = tmp.newFile("plain.mp3")
        file.writeBytes(ByteArray(64) { 0x55 })
        assertNull(Id3TitleReader.readTitle(file))
    }

    @Test
    fun returnsNullWhenTitleFrameMissing() {
        val payload = "TPE1".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 0, 0, 4, 0, 0, 0x03) + byteArrayOf(0x41)
        val header = "ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 0, 0) + syncSafe(payload.size)
        val file = tmp.newFile("notitle.mp3")
        file.writeBytes(header + payload)
        assertNull(Id3TitleReader.readTitle(file))
    }

    @Test
    fun missingFileReturnsNull() {
        assertNull(Id3TitleReader.readTitle(File(tmp.root, "nope.mp3")))
    }
}
