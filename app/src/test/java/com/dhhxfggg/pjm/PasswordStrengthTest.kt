package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.component.evaluatePasswordStrength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 密码强度评分测试（直接调用 UI 使用的真实函数，不复制实现）。
 *
 * 回归目标：
 * 1. 判定顺序曾经是「含字母+数字 → 0.8」在「长度 ≥ 10 → 1.0」之前，
 *    于是 20 位字母数字混合密码永远只得 0.8（显示「中」），
 *    而 10 位纯字母反而满分 —— 越安全的密码被判得越低。
 * 2. 修顺序时又差点引入反向回归：只看长度会把 aaaaaaaa 判成 0.7，
 *    而 0.7 对应绿色「强」，等于把弱密码高估。
 */
class PasswordStrengthTest {
    @Test
    fun longMixedPasswordReachesFullStrength() {
        assertEquals(
            "20 位字母数字混合密码必须满分：旧顺序把它压在 0.8，比 10 位纯字母还低",
            1f,
            evaluatePasswordStrength("abcdefghij1234567890"),
            0.001f,
        )
    }

    @Test
    fun eightCharSingleClassPasswordIsNotGreen() {
        // 0.7 对应绿色「强」。8 位纯小写只有 1 种字符，绝不能判成强。
        val s = evaluatePasswordStrength("aaaaaaaa")
        assertTrue("8 位纯小写密码不能显示为「强」（实际 $s）", s <= 0.6f)
    }

    @Test
    fun eightCharMixedPasswordIsModeratelyStrong() {
        val s = evaluatePasswordStrength("abcd1234")
        assertEquals("8 位含字母数字应落在「中偏好」", 0.8f, s, 0.001f)
    }

    @Test
    fun middleLengthSingleClassStaysMedium() {
        val s = evaluatePasswordStrength("abcdefgh")
        assertTrue("8 位纯字母不能判成强（实际 $s）", s <= 0.6f)
    }

    @Test
    fun veryShortPasswordIsWeak() {
        assertEquals(0.3f, evaluatePasswordStrength("abc1"), 0.001f)
        assertEquals(0f, evaluatePasswordStrength(""), 0.001f)
    }
}
