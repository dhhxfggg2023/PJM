package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.NamedShareFile
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 分享副本文件名清洗的纯 JVM 单测（计入 JaCoCo 行覆盖）。
 * 这条是路径穿越防线：显示名来自原始文件名或 ID3 标题，不可信。
 */
class NamedShareFileTest {
    @Test
    fun stripsPathSegments() {
        assertEquals("a.mp3", NamedShareFile.sanitizeFileName("../../../databases/a.mp3"))
        assertEquals("a.mp3", NamedShareFile.sanitizeFileName("C:\\\\users\\\\a.mp3"))
    }

    @Test
    fun blocksDotSegments() {
        assertEquals("file", NamedShareFile.sanitizeFileName(".."))
        assertEquals("file", NamedShareFile.sanitizeFileName("."))
        assertEquals("file", NamedShareFile.sanitizeFileName("   "))
    }

    @Test
    fun replacesIllegalCharsAndControls() {
        assertEquals("b_c.txt", NamedShareFile.sanitizeFileName("a/b:c.txt"))
        assertEquals("a_b", NamedShareFile.sanitizeFileName("a\u0000b"))
    }

    @Test
    fun truncatesStemButKeepsExtension() {
        val long = "a".repeat(200) + ".mp3"
        val result = NamedShareFile.sanitizeFileName(long)
        assertEquals(120, result.length)
        assertEquals(".mp3", result.takeLast(4))
    }

    @Test
    fun keepsNormalName() {
        assertEquals("晴天 2026.flac", NamedShareFile.sanitizeFileName("晴天 2026.flac"))
    }
}
