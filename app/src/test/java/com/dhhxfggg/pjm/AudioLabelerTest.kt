package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.AudioLabeler
import com.dhhxfggg.pjm.domain.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音频显示名规则：入库与历史回填共用同一套判定，任何一处改动都必须先过这里。
 */
class AudioLabelerTest {
    private val machine: (String) -> Boolean = { raw ->
        val base = raw.substringBeforeLast('.').trim()
        base.isEmpty() ||
            base.matches(Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")) ||
            (base.length >= 16 && base.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) ||
            (base.length >= 9 && base.all { it.isDigit() }) ||
            base.matches(Regex("^-?[0-9]{1,6}_[0-9]{10,}$|^[0-9]{10,}_[0-9]{1,6}$"))
    }

    @Test
    fun machineNameIsReplacedByTagTitle() {
        assertEquals("晴天.mp3", AudioLabeler.resolve("0b5c1e9f7a2d4c88.mp3", "晴天", "mp3", machine))
    }

    @Test
    fun readableFileNameIsKeptEvenWhenTagExists() {
        // 用户自己起的名字比标签更贴近他的记忆，不能被标签覆盖
        assertEquals("周杰伦 - 晴天.mp3", AudioLabeler.resolve("周杰伦 - 晴天.mp3", "晴天", "mp3", machine))
    }

    @Test
    fun missingTagKeepsOriginalName() {
        assertEquals("0b5c1e9f7a2d4c88.mp3", AudioLabeler.resolve("0b5c1e9f7a2d4c88.mp3", null, "mp3", machine))
        assertEquals("0b5c1e9f7a2d4c88.mp3", AudioLabeler.resolve("0b5c1e9f7a2d4c88.mp3", "   ", "mp3", machine))
    }

    @Test
    fun titleAlreadyEndingWithExtensionIsNotDuplicated() {
        assertEquals("晴天.mp3", AudioLabeler.resolve("123456789.mp3", "晴天.mp3", "mp3", machine))
    }

    @Test
    fun overLongTitleIsTruncated() {
        val result = AudioLabeler.resolve("123456789.flac", "标".repeat(300), "flac", machine)
        assertEquals(AudioLabeler.MAX_TITLE_LENGTH + ".flac".length, result.length)
    }

    @Test
    fun telegramNumericIdNameIsReplacedByTagTitle() {
        // 真机样本：Telegram 保存到 Android/data 的音频名形如 5_6161158262881265685.mp3
        val tgName = "5_6161158262881265685.mp3"
        assertTrue(FileUtils.isMachineNameText(tgName))
        assertEquals("晴天.mp3", AudioLabeler.resolve(tgName, "晴天", "mp3", machine))
    }

    @Test
    fun extensionlessTitleKeepsNoTrailingDot() {
        assertEquals("晴天", AudioLabeler.resolve("123456789", "晴天", "", machine))
    }

    @Test
    fun mojibakeNameIsRepairedOrFallsBackToTagTitle() {
        val garbled = String("晴天".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1) + ".mp3"
        assertEquals("晴天.mp3", AudioLabeler.resolve(garbled, "晴天", "mp3", machine))
        // 修不出来但标签有真名时，用标签真名替换乱码名
        val unrepairable = "ÃÃ.mp3"
        assertEquals("晴天.mp3", AudioLabeler.resolve(unrepairable, "晴天", "mp3", machine))
    }
}
