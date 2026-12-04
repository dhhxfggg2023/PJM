package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.util.AudioLabeler
import com.dhhxfggg.pjm.domain.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 音频显示名的真机测试：这里才有真正的 MediaMetadataRetriever。
 *
 * JVM 测试只覆盖纯字符串规则（[AudioLabelerTest]），标签到底能不能读出来
 * 必须在设备上验证 —— 这正是「播放器里能看到名字、列表里看不到」的那一环。
 */
@RunWith(AndroidJUnit4::class)
class AudioLabelerDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /**
     * 造一个带 ID3v2.3 TIT2 标签的最小 MP3。
     *
     * 不用现成素材：测试必须自带夹具，否则在没有音频文件的设备上会被跳过，
     * 而这恰恰是最需要验证的场景。
     */
    private fun taggedMp3(title: String): File {
        // 编码字节 0x01 = 带 BOM 的 UTF-16。TIT2 是纯文本帧，
        // 没有语言字段（那是 TXXX 这类帧才有的），直接跟 BOM + 正文。
        val titleBytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + title.toByteArray(Charsets.UTF_16LE)
        val frameBody = byteArrayOf(0x01) + titleBytes
        val frame =
            "TIT2".toByteArray(Charsets.ISO_8859_1) +
                byteArrayOf(
                    ((frameBody.size shr 24) and 0xFF).toByte(),
                    ((frameBody.size shr 16) and 0xFF).toByte(),
                    ((frameBody.size shr 8) and 0xFF).toByte(),
                    (frameBody.size and 0xFF).toByte(),
                    0,
                    0,
                ) +
                frameBody
        val size = frame.size
        val id3 =
            "ID3".toByteArray(Charsets.ISO_8859_1) +
                byteArrayOf(0x03, 0x00, 0x00) +
                byteArrayOf(
                    ((size shr 21) and 0x7F).toByte(),
                    ((size shr 14) and 0x7F).toByte(),
                    ((size shr 7) and 0x7F).toByte(),
                    (size and 0x7F).toByte(),
                ) +
                frame
        // MPEG-1 Layer III / 128kbps / 44.1kHz / 立体声，帧长 417 字节；给几帧让解析器采信
        val frameHeader = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00.toByte())
        val mp3Frame = frameHeader + ByteArray(413)
        val file = File(context.cacheDir, "tagged_test.mp3")
        file.writeBytes(id3 + mp3Frame + mp3Frame + mp3Frame)
        return file
    }

    @Test
    fun tagTitleIsReadableFromCabinetStyleFile() {
        val file = taggedMp3("晴天")
        assertEquals("晴天", AudioLabeler.readTitle(file))
        file.delete()
    }

    @Test
    fun machineNameBecomesTagTitle() {
        val file = taggedMp3("晴天")
        val resolved =
            AudioLabeler.resolve(
                rawName = "0b5c1e9f7a2d4c88.mp3",
                title = AudioLabeler.readTitle(file),
                extension = "mp3",
                isMachineName = { FileUtils.isMachineNameText(it) },
            )
        assertEquals("晴天.mp3", resolved)
        file.delete()
    }

    @Test
    fun readableNameIsNotOverwrittenByTag() {
        val file = taggedMp3("晴天")
        val resolved =
            AudioLabeler.resolve(
                rawName = "我的录音.mp3",
                title = AudioLabeler.readTitle(file),
                extension = "mp3",
                isMachineName = { FileUtils.isMachineNameText(it) },
            )
        assertEquals("我的录音.mp3", resolved)
        file.delete()
    }

    @Test
    fun untaggedFileKeepsFileName() {
        val file = File(context.cacheDir, "untagged.mp3")
        val frameHeader = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00.toByte())
        file.writeBytes(frameHeader + ByteArray(413) + frameHeader + ByteArray(413))
        assertEquals(null, AudioLabeler.readTitle(file))
        file.delete()
    }

    @Test
    fun isMachineNameTextRecognisesUuidAndHash() {
        assertEquals(true, FileUtils.isMachineNameText("0b5c1e9f7a2d4c88.mp3"))
        assertEquals(true, FileUtils.isMachineNameText("0eb14345-1234-4abc-9def-0123456789ab.mp4"))
        assertEquals(false, FileUtils.isMachineNameText("我的录音.mp3"))
    }
}
