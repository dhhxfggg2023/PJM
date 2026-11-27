package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.TextDecoding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编码识别的双向回归测试。
 *
 * 两个方向都实测踩过：
 *
 * 1. **漏认**：无 BOM 的纯中文 UTF-16 被判成 GB18030，整本乱码。
 *    候选集里原本根本没有 UTF-16。
 *
 * 2. **误认**（修第 1 条时引入的严重回归）：把 UTF-16 加进候选后，
 *    纯 ASCII 的 XML 被 UTF-16LE 解码成 `㼼浸⁬敶獲潩㵮` 这类汉字，
 *    而评分函数给每个汉字 +3 分，于是**乱码得分 2.18 高于正确 UTF-8 的 1.00**，
 *    整个 EPUB 的 container.xml / opf 被解成乱码，书籍加载直接返回 null。
 *    修复后评分增加了「零 ASCII」「汉字占比 >90% 且无标点」两项惩罚。
 */
class EncodingDetectionTest {
    @Test
    fun pureAsciiXmlIsNotMisreadAsUtf16() {
        // 这是实际让两个 EPUB 用例挂掉的字节形态
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><container><rootfile full-path=\"OEBPS/content.opf\"/></container>"
        val bytes = xml.toByteArray(Charsets.UTF_8)
        val decoded = TextDecoding.decode(bytes)
        assertEquals("纯 ASCII 的 XML 必须原样解出", xml, decoded)
        assertTrue("不得出现替换字符", !decoded.contains('\uFFFD'))
    }

    @Test
    fun asciiScoresHigherForCorrectDecoding() {
        val xml = "<package version=\"3.0\"><metadata><dc:title>book</dc:title></metadata></package>"
        val bytes = xml.toByteArray(Charsets.UTF_8)
        val correct = TextDecoding.score(String(bytes, Charsets.UTF_8))
        val wrong = TextDecoding.score(String(bytes, Charsets.UTF_16LE))
        assertTrue("正确解码的得分必须高于 UTF-16 误读（correct=$correct, wrong=$wrong）", correct > wrong)
    }

    @Test
    fun pureCjkUtf16IsStillRecognized() {
        // 方向 1 不能因为方向 2 的修复而丢失
        val text = "这是一个纯中文测试没有英文数字"
        assertEquals("UTF-16LE", text, TextDecoding.decode(text.toByteArray(Charsets.UTF_16LE)))
        assertEquals("UTF-16BE", text, TextDecoding.decode(text.toByteArray(Charsets.UTF_16BE)))
    }

    @Test
    fun utf8ChineseTextStillDecodesCorrectly() {
        val text = "这是一段中文内容用于测试编码识别"
        assertEquals(text, TextDecoding.decode(text.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun bomStillTakesPriority() {
        val text = "带 BOM 的内容"
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
        assertEquals(text, TextDecoding.decode(withBom))
    }
}
