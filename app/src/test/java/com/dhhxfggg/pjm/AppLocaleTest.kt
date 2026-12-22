package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.AppLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 应用内语言的纯逻辑回归：设置值 → Locale 的映射必须稳定。
 *
 * 真正生效走系统 LocaleManager（API 33+）或配置包装（低版本），属于设备实测范围；
 * 这里锁住「三个选项、system 跟随系统、未知值安全回退」这些不依赖设备的事实。
 */
class AppLocaleTest {
    @Test
    fun threeOptionsWithSystemFirst() {
        assertEquals(listOf(AppLocale.SYSTEM, AppLocale.ZH_CN, AppLocale.EN), AppLocale.options)
    }

    @Test
    fun systemAndUnknownValuesFollowSystem() {
        assertNull(AppLocale.localeFor(AppLocale.SYSTEM))
        assertNull(AppLocale.localeFor(null))
        assertNull(AppLocale.localeFor("fr-FR"))
        assertFalse(AppLocale.isExplicit(AppLocale.SYSTEM))
        assertFalse(AppLocale.isExplicit(null))
    }

    @Test
    fun explicitValuesMapToLocales() {
        assertEquals(Locale.SIMPLIFIED_CHINESE, AppLocale.localeFor(AppLocale.ZH_CN))
        assertEquals(Locale.ENGLISH, AppLocale.localeFor(AppLocale.EN))
        assertTrue(AppLocale.isExplicit(AppLocale.ZH_CN))
        assertTrue(AppLocale.isExplicit(AppLocale.EN))
    }
}
