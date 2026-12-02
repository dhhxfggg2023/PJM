package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.AudioLabeler
import org.junit.Assert.assertEquals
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
            (base.length >= 9 && base.all { it.isDigit() })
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
    fun extensionlessTitleKeepsNoTrailingDot() {
        assertEquals("晴天", AudioLabeler.resolve("123456789", "晴天", "", machine))
    }
}
