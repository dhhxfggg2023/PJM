package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.theme.MAX_CHAT_FONT_SCALE
import com.dhhxfggg.pjm.ui.theme.MIN_CHAT_FONT_SCALE
import com.dhhxfggg.pjm.ui.theme.resolveChatFontScale
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「AI 文字大小」的取值归一化。
 *
 * ### 为什么要测这个而不是直接量字号
 * 字号最终由 Compose 在组合期算出来，量它要起 Robolectric + 布局；
 * 而**出问题的地方**是偏好值本身：设置项写进的是 Float，
 * 旧版本、手改的偏好文件、以及滑杆边界都会产生 0、负数、NaN。
 * 这些值一旦漏进 `sp`，是布局测量阶段的崩溃，堆栈指不到设置项。
 *
 * 所以被测的是「读数 → 合法倍数」这一步，它是唯一的入口。
 */
class AiFontScaleTest {
    @Test
    fun `默认值就是设计稿原尺寸`() {
        assertEquals(1f, resolveChatFontScale(1f), 0f)
    }

    @Test
    fun `过小的倍数被抬到下限`() {
        assertEquals(MIN_CHAT_FONT_SCALE, resolveChatFontScale(0.2f), 0f)
        assertEquals(MIN_CHAT_FONT_SCALE, resolveChatFontScale(0f), 0f)
        assertEquals(MIN_CHAT_FONT_SCALE, resolveChatFontScale(-3f), 0f)
    }

    @Test
    fun `过大的倍数被压到上限`() {
        assertEquals(MAX_CHAT_FONT_SCALE, resolveChatFontScale(9f), 0f)
    }

    @Test
    fun `非法浮点数回落到原尺寸`() {
        // NaN 与 Infinity 都不能进 sp：NaN 的比较恒为 false，
        // coerceIn 会原样放过它，最终在布局阶段炸掉。
        assertEquals(1f, resolveChatFontScale(Float.NaN), 0f)
        assertEquals(1f, resolveChatFontScale(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, resolveChatFontScale(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun `区间内的值原样保留`() {
        assertEquals(1.15f, resolveChatFontScale(1.15f), 0f)
        assertEquals(MAX_CHAT_FONT_SCALE, resolveChatFontScale(MAX_CHAT_FONT_SCALE), 0f)
        assertEquals(MIN_CHAT_FONT_SCALE, resolveChatFontScale(MIN_CHAT_FONT_SCALE), 0f)
    }
}
