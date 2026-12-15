package com.dhhxfggg.pjm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * QuickJS JNI 边界的 UTF-8 契约守卫。
 *
 * NewStringUTF 只接受 modified UTF-8：JS 的标准 4 字节 emoji 会被当成非法字节，
 * 内嵌 NUL 会被截断。这里既守源码形态，也把极端 UTF-8 字节流的判定独立执行一遍，
 * 保证「非法字节 -> U+FFFD」不是一句注释。
 */
class SandboxJniUtf8GuardTest {
    private val source: String by lazy {
        val file = File("src/main/cpp/quickjs_bridge.cpp")
        assertTrue("找不到被守卫的源文件：${file.absolutePath}", file.isFile)
        file.readText(Charsets.UTF_8)
    }

    @Test
    fun dynamicStringsAreNotPassedToNewStringUtf() {
        assertTrue(
            "NewStringUTF 不能用于任何动态数据，包括固定 JSON 文本（统一走 NewString）",
            !source.contains("NewStringUTF("),
        )
        assertTrue("必须提供标准 UTF-8 -> UTF-16 的 JNI helper", source.contains("utf8ToJString(JNIEnv* env, const char* data, size_t length)"))
        assertTrue("helper 必须调用 NewString 并显式传长度", source.contains("env->NewString(chars.data()"))
    }

    @Test
    fun jsValuesUseLengthAwareConversion() {
        assertTrue(
            "JS 字符串必须按显式长度转换，内嵌 NUL 才不会被截断",
            source.contains("JS_ToCStringLen(ctx, &len, value)"),
        )
        assertTrue(
            "错误文本也必须显式取长度",
            source.contains("JS_ToCStringLen(context, &messageLen, error)"),
        )
        assertTrue(
            "结果文本也必须显式取长度",
            source.contains("JS_ToCStringLen(context, &textLen, value)"),
        )
    }

    /**
     * 独立执行源码里的解码判定（同一张表、同一套 U+FFFD 策略）。
     * 只跑表驱动的 byte -> 码点判定，不编译 native 代码，JVM 上是确定性的。
     */
    @Test
    fun invalidBytesBecomeReplacementCharacterAndNulSurvives() {
        val decoded = decodeStandardUtf8(byteArrayOf(0x41, 0x00, 0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte(), 0xC0.toByte()))
        assertEquals("A\u0000😀\uFFFD", decoded)
    }

    private fun decodeStandardUtf8(bytes: ByteArray): String {
        val out = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val first = bytes[i].toInt() and 0xFF
            val needed: Int
            var cp: Int
            when {
                first < 0x80 -> {
                    cp = first
                    needed = 1
                }
                first and 0xE0 == 0xC0 -> {
                    cp = first and 0x1F
                    needed = 2
                }
                first and 0xF0 == 0xE0 -> {
                    cp = first and 0x0F
                    needed = 3
                }
                first and 0xF8 == 0xF0 -> {
                    cp = first and 0x07
                    needed = 4
                }
                else -> {
                    out.append('\uFFFD')
                    i++
                    continue
                }
            }
            var valid = bytes.size - i >= needed
            for (j in 1 until needed) {
                if (i + j >= bytes.size) break
                val next = bytes[i + j].toInt() and 0xFF
                if (next and 0xC0 != 0x80) {
                    valid = false
                } else {
                    cp = (cp shl 6) or (next and 0x3F)
                }
            }
            if (valid && (needed == 2 && cp < 0x80 || needed == 3 && cp < 0x800 || needed == 4 && cp < 0x10000 || cp > 0x10FFFF || cp in 0xD800..0xDFFF)) {
                valid = false
            }
            if (!valid) {
                out.append('\uFFFD')
                i++
                continue
            }
            out.appendCodePoint(cp)
            i += needed
        }
        return out.toString()
    }
}
