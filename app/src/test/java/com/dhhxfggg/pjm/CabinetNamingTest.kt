package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.CabinetNaming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/**
 * CabinetNaming 容器命名规范的纯 JVM 单元测试（不依赖 Android / 网络）。
 *
 * 覆盖：毫秒→可读时间换算、缺省卷号补全、规范名保持不变、非容器返回 null。
 * 注意：时间换算依赖默认时区，因此只断言"毫秒样本换算后与同毫秒的 formatReadable 一致"，
 * 不写死具体字符串，保证任何时区/机器下稳定。
 */
class CabinetNamingTest {
    // 固定毫秒样本（任意值，仅用于自洽断言）
    private val sampleMillis = 1767225600000L

    // ---------- 毫秒 → 可读时间换算 ----------
    @Test
    fun legacyMillis_convertToReadable() {
        val readable = CabinetNaming.formatReadable(sampleMillis)
        // 格式必须 yyyyMMdd_HHmmssSSS：8 + 1 + 9 = 18 位数字（毫秒精度，
        // 避免同一秒内两次导出/打包算出相同的容器名而互相覆盖）
        assertEquals(18, readable.length)
        assertEquals("_", readable[8].toString())
        assertNull("应全为数字（除第 9 位下划线）", readable.filterIndexed { i, c -> i != 8 && !c.isDigit() }.takeIf { it.isNotEmpty() })

        val converted = CabinetNaming.legacyToCanonicalName("Export_$sampleMillis.pjm.1")
        assertEquals("Export_$readable.pjm.1", converted)
    }

    // ---------- 缺省卷号补全 ----------
    @Test
    fun missingVolumeSuffix_appendsDot1() {
        assertEquals("Random_20260715_183000.pjm.1", CabinetNaming.legacyToCanonicalName("Random_20260715_183000.pjm"))
    }

    @Test
    fun hasVolumeSuffix_keepsVolume() {
        assertEquals("Pack_20260715_183000.pjm.3", CabinetNaming.legacyToCanonicalName("Pack_20260715_183000.pjm.3"))
    }

    // ---------- 已是规范名 → 原样返回 ----------
    @Test
    fun canonicalName_returnsItself() {
        assertEquals("Export_20260715_183000.pjm.1", CabinetNaming.legacyToCanonicalName("Export_20260715_183000.pjm.1"))
        assertEquals("single.pjm.1", CabinetNaming.legacyToCanonicalName("single.pjm.1"))
    }

    // ---------- 毫秒 + 缺卷号组合 ----------
    @Test
    fun legacyMillis_withoutVolume_appendsDot1() {
        val readable = CabinetNaming.formatReadable(sampleMillis)
        assertEquals(
            "Export_$readable.pjm.1",
            CabinetNaming.legacyToCanonicalName("Export_$sampleMillis.pjm"),
        )
    }

    // ---------- 非容器 → null ----------
    @Test
    fun nonContainer_returnsNull() {
        assertNull(CabinetNaming.legacyToCanonicalName("photo.jpg"))
        assertNull(CabinetNaming.legacyToCanonicalName("notes.txt"))
        assertNull(CabinetNaming.legacyToCanonicalName("archive.zip"))
    }

    // ---------- 毫秒字段非法（非 13 位数字）→ 视为普通主体，仅补卷号 ----------
    @Test
    fun malformedMillis_treatedAsPlainBody() {
        // "176722560000" 只有 12 位 → 不被当作毫秒，仅补 .pjm.1
        assertEquals("Export_176722560000.pjm.1", CabinetNaming.legacyToCanonicalName("Export_176722560000.pjm"))
    }

    // ---------- 卷号非法 ----------
    @Test
    fun malformedVolume_returnsNull() {
        assertNull(CabinetNaming.legacyToCanonicalName("Export_20260715_183000.pjm.x"))
    }

    // ---------- 非公历/非 ASCII 区域设置 ----------
    @Test
    fun formatReadable_ignoresLocaleCalendar() {
        // 泰语区域默认使用佛历（BuddhistCalendar），年份是 2569 而不是 2026，
        // 而且部分区域会输出非 ASCII 数字。命名一旦带上这些字符：
        //  1. 与迁移正则 LEGACY_MILLIS_NAME 的 \\d{13} 天然不匹配；
        //  2. 文件名在不同区域设备之间不可互换，跨设备解包找不到容器。
        // 命名时间戳是机器标识，必须与显示语言无关，只认公历 + ASCII 数字。
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("th-TH-u-ca-buddhist"))
            val readable = CabinetNaming.formatReadable(sampleMillis)
            assertEquals(18, readable.length)
            assertNull(
                "命名时间戳必须是纯 ASCII 数字（除第 9 位下划线），实际=$readable",
                // 必须用 '0'..'9' 而不是 Char.isDigit()：ar-EG 等区域的本地数字
                // （٠١٢…）isDigit() 同样返回 true，那会让这条守门断言假通过。
                readable.filterIndexed { i, c -> i != 8 && c !in '0'..'9' }.takeIf { it.isNotEmpty() },
            )
            assertNull("下标 8 必须是下划线，实际=$readable", readable[8].takeUnless { it == '_' })
            // 公历换算：毫秒样本是 2026-01-01T00:00:00Z 附近，年份必须以 20 开头
            assertNull("必须是公历年份而不是佛历，实际=$readable", readable.substring(0, 4).takeUnless { it.startsWith("20") })
        } finally {
            Locale.setDefault(original)
        }
    }
}
