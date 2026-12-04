package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.navigation.ShortcutRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 桌面快捷方式的路由解析（#6）。
 *
 * 旧实现读 `intent.getStringExtra("shortcutId")`，而系统注入的是
 * `Intent.EXTRA_SHORTCUT_ID` —— 键名对不上，这段路由从来就没生效过，
 * 点快捷方式只会打开主界面。现在改用 data URI（`pjm://shortcut/<动作>`）。
 */
class F8ShortcutRouteTest {
    @Test
    fun cabinetShortcutIsParsed() {
        assertEquals(ShortcutRoute.ACTION_CABINET, ShortcutRoute.parse("pjm://shortcut/cabinet"))
    }

    @Test
    fun encryptShortcutIsParsed() {
        assertEquals(ShortcutRoute.ACTION_ENCRYPT, ShortcutRoute.parse("pjm://shortcut/encrypt"))
    }

    @Test
    fun schemeIsCaseInsensitive() {
        assertEquals(ShortcutRoute.ACTION_CABINET, ShortcutRoute.parse("PJM://SHORTCUT/CABINET"))
    }

    @Test
    fun trailingSlashAndQueryStringAreIgnored() {
        assertEquals(ShortcutRoute.ACTION_CABINET, ShortcutRoute.parse("pjm://shortcut/cabinet/"))
        assertEquals(ShortcutRoute.ACTION_CABINET, ShortcutRoute.parse("pjm://shortcut/cabinet?x=1"))
        assertEquals(ShortcutRoute.ACTION_CABINET, ShortcutRoute.parse("pjm://shortcut/cabinet#frag"))
    }

    @Test
    fun foreignSchemesAreRejected() {
        // 外部 Intent（content://、file://）绝不能被当成快捷方式路由
        assertNull(ShortcutRoute.parse("content://media/external/video/123"))
        assertNull(ShortcutRoute.parse("file:///storage/emulated/0/a.mp4"))
        assertNull(ShortcutRoute.parse("http://example.com/shortcut/cabinet"))
        assertNull(ShortcutRoute.parse("https://evil.example/pjm://shortcut/cabinet"))
    }

    @Test
    fun unknownHostOrActionIsRejected() {
        assertNull(ShortcutRoute.parse("pjm://other/cabinet"))
        assertNull(ShortcutRoute.parse("pjm://shortcut/unknown"))
        assertNull(ShortcutRoute.parse("pjm://shortcut/"))
    }

    @Test
    fun malformedInputIsRejected() {
        assertNull(ShortcutRoute.parse(null))
        assertNull(ShortcutRoute.parse(""))
        assertNull(ShortcutRoute.parse("   "))
        assertNull(ShortcutRoute.parse("pjm:/shortcut/cabinet"))
        assertNull(ShortcutRoute.parse("pjm://shortcut"))
    }

    @Test
    fun dataUriRoundTripsThroughParse() {
        listOf(ShortcutRoute.ACTION_CABINET, ShortcutRoute.ACTION_ENCRYPT).forEach { action ->
            assertEquals(action, ShortcutRoute.parse(ShortcutRoute.dataUri(action)))
        }
    }
}
