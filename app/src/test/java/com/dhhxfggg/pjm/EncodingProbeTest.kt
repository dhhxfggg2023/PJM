package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.TextDecoding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

/**
 * 编码识别的回归测试。
 *
 * ### 为什么这组断言必须有
 *
 * 纯 ASCII 文本按 UTF-16 解码时，每两个字节会拼成一个 CJK 区汉字，
 * 而汉字评分（+3）高于 ASCII（+1）—— **乱码的得分反而更高**。
 *
 * 实测（修复前）：17 个纯 ASCII 样本里 **11 个整本乱码**，
 * 而且能否躲过取决于**长度奇偶**：`Lorem ipsum dolor sit amet\n`（27 字节）
 * 侥幸躲过，`Hello world\n`（12 字节）却中招 —— 用户完全无法预测。
 *
 * 「打开一个 txt 文件」是这个应用最基础的功能，这条路断不得。
 */
class EncodingProbeTest {
    @Test
    fun pureAsciiFilesAreDecodedCorrectly() {
        val samples =
            listOf(
                "Hello world\n",
                "notes\n",
                "abc\ndef\n",
                "abcdefghi\n",
                "Hello World\n",
                "One\nTwo\nThree\n",
                "The quick brown fox jumps over the lazy dog\n",
                "hello\n",
                "Lorem ipsum dolor sit amet\n",
                "{\n  \"a\": 1\n}\n",
                "x = 1\n",
                "line1\nline2\nline3\nline4\n",
                "test\n",
                "a\n",
                "ab\n",
                "abc\n",
                "def\n",
            )
        for (s in samples) {
            assertEquals(
                "纯 ASCII 文件必须原样解出：" + s.replace("\n", "\\n"),
                s,
                TextDecoding.decode(s.toByteArray(Charsets.UTF_8)),
            )
        }
    }

    /**
     * 全长度扫描：任何长度的纯 ASCII 都不能乱码。
     *
     * 之前的问题是「长度奇偶决定生死」，所以只测几个固定样本不够 ——
     * 必须把 1..200 字节全覆盖。
     */
    @Test
    fun pureAsciiIsCorrectAtEveryLength() {
        val unit = "The quick brown fox jumps over the lazy dog. "
        for (n in 1..200) {
            val s = unit.take(n)
            assertEquals(
                "长度 $n 的纯 ASCII 必须原样解出",
                s,
                TextDecoding.decode(s.toByteArray(Charsets.UTF_8)),
            )
        }
    }

    /** 纯 ASCII 里的换行、制表符也不能被改 */
    @Test
    fun pureAsciiWithControlCharactersIsCorrect() {
        val s = "a\tb\r\nc\td\n"
        assertEquals(s, TextDecoding.decode(s.toByteArray(Charsets.UTF_8)))
    }

    /**
     * UTF-8 中文里混入坏字节时，**不能整本翻成 GB18030 乱码**。
     *
     * GB18030 能解 UTF-8 字节恰恰说明它不是 GB18030。
     * 让它参与竞争的后果是：UTF-8 解码出的 U+FFFD（扣 12 分）比
     * GB18030 解出的「看起来像中文」的错字（+3 分）得分低，于是**整本**乱码。
     */
    @Test
    fun chineseWithOneBadByteDoesNotGarbleTheWholeFile() {
        val text = "你好，世界。这是一段中文文字。"
        val expected = text.count { it.code in 0x4E00..0x9FFF }
        val clean = text.toByteArray(Charsets.UTF_8)
        val bytes = clean.copyOf(clean.size + 1)
        bytes[clean.size] = 0xFF.toByte()
        val decoded = TextDecoding.decode(bytes)
        val cjk = decoded.count { it.code in 0x4E00..0x9FFF }
        assertTrue(
            "坏字节只该影响局部，汉字数 $cjk / $expected，实际: ${decoded.take(30)}",
            cjk >= expected,
        )
    }

    /**
     * 坏字节出现在各个位置时，主体中文都要保住。
     *
     * 断言用「至少保住原文的 80%」而不是「一个不少」：
     * 一个坏字节会吃掉**它所在的那个字符**（UTF-8 里是 1~3 字节），
     * 那个字确实无法恢复 —— 要求「一个不少」等于要求解码器凭空补字。
     *
     * 要防的是**整本乱码**：GB18030 误判会让 100% 的字都变错字。
     */
    @Test
    fun chineseSurvivesBadByteAtAnyPosition() {
        val text = "你好，世界。这是一段文字！"
        val expected = text.count { it.code in 0x4E00..0x9FFF }
        val base = text.toByteArray(Charsets.UTF_8)
        for (pos in base.indices) {
            val bytes = base.copyOf()
            bytes[pos] = 0xFF.toByte()
            val cjk = TextDecoding.decode(bytes).count { it.code in 0x4E00..0x9FFF }
            assertTrue(
                "位置 $pos 的坏字节不该让整本乱码（汉字 $cjk / $expected，至少要保住 80%）",
                cjk >= (expected * 8 / 10),
            )
        }
    }

    /** 正常路径不能被这次修复带坏 */
    @Test
    fun normalPathsStillWork() {
        assertEquals("你好，世界", TextDecoding.decode("你好，世界".toByteArray(Charsets.UTF_8)))
        assertEquals("你好，世界", TextDecoding.decode("你好，世界".toByteArray(Charsets.UTF_16LE)))
        assertEquals("你好，世界", TextDecoding.decode("你好，世界".toByteArray(Charsets.UTF_16BE)))
    }

    /** GB18030 中文（真实 GBK 文件）必须仍然解对 */
    @Test
    fun gb18030ChineseStillWorks() {
        val text = "这是一段简体中文内容，用来验证编码识别。"
        val gbk = runCatching { Charset.forName("GB18030") }.getOrNull() ?: return
        val bytes = text.toByteArray(gbk)
        val decoded = TextDecoding.decode(bytes)
        assertTrue(
            "GB18030 中文必须解出中文，实际: ${decoded.take(20)}",
            decoded.count { it.code in 0x4E00..0x9FFF } >= text.count { it.code in 0x4E00..0x9FFF } - 1,
        )
    }
}
