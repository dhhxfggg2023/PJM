package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.navigation.NavTab
import com.dhhxfggg.pjm.ui.navigation.NavTabPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 底部导航页签的可见性判定。
 *
 * 需求：功能页会越来越多，用户应当能把不用的页面收起来。三条不变式必须成立：
 * 1. 主页永远可见（藏掉等于把用户关在当前页）；
 * 2. 未知 id 不影响可见性（旧版本写的键、手工改坏的偏好不能让底栏空掉）；
 * 3. 当前页被收起时必须回落，否则那一页变成没有入口的孤岛。
 */
class NavTabPolicyTest {
    @Test
    fun default_showsAllTabs() {
        assertEquals(NavTab.entries, NavTabPolicy.visibleTabs(emptySet()))
    }

    @Test
    fun hiddenDiscovery_isExcluded() {
        val visible = NavTabPolicy.visibleTabs(setOf(NavTab.DISCOVERY.id))
        assertFalse(NavTab.DISCOVERY in visible)
        assertTrue(NavTab.HOME in visible)
        assertTrue(NavTab.SETTINGS in visible)
    }

    @Test
    fun home_cannotBeHidden() {
        // 即使用户偏好里写了 home，也必须被钉住：否则应用没有任何常驻入口
        val visible = NavTabPolicy.visibleTabs(setOf(NavTab.HOME.id))
        assertTrue("主页必须永远可见", NavTab.HOME in visible)
    }

    @Test
    fun unknownId_isIgnored() {
        // 未知 id（旧版本/手改偏好）不能让底栏少项
        assertEquals(NavTab.entries, NavTabPolicy.visibleTabs(setOf("not_a_tab")))
    }

    @Test
    fun order_followsDeclaration() {
        // 过滤不能打乱顺序：底栏顺序必须与 NavTab 声明一致，否则位置会随设置跳变。
        // 隐藏「发现」后剩下主页 / 聊天 / 设置 —— 顺序与声明一致。
        val visible = NavTabPolicy.visibleTabs(setOf(NavTab.DISCOVERY.id))
        assertEquals(listOf(NavTab.HOME, NavTab.CHAT, NavTab.SETTINGS), visible)
    }

    @Test
    fun settings_cannotBeHidden() {
        // 真实事故：设置页被藏掉后，用户再也打不开设置，也就无法把它改回来。
        // 应用里没有第二条通往设置页的路径（无深链接、无其他页面入口），
        // 藏掉它等于把用户永久锁在主页。
        val visible = NavTabPolicy.visibleTabs(setOf(NavTab.SETTINGS.id))
        assertTrue("设置页必须永远可见，否则用户无法取消隐藏", NavTab.SETTINGS in visible)
    }

    @Test
    fun settings_inPinnedSet() {
        assertTrue(NavTab.SETTINGS in NavTabPolicy.PINNED)
        assertTrue(NavTab.HOME in NavTabPolicy.PINNED)
    }

    @Test
    fun sanitize_dropsPinnedAndUnknownIds() {
        // 老版本能把 settings 存进隐藏集合，升级后必须被清掉：
        // 否则设置页里的开关会显示「已关闭」，而页面其实可见，状态自相矛盾。
        val cleaned = NavTabPolicy.sanitize(setOf(NavTab.SETTINGS.id, NavTab.HOME.id, "bogus"))
        assertTrue("设置页不得残留在隐藏集合里", cleaned.isEmpty())
    }

    @Test
    fun sanitize_keepsLegitimateHiddenTab() {
        val cleaned = NavTabPolicy.sanitize(setOf(NavTab.DISCOVERY.id, NavTab.SETTINGS.id))
        assertEquals(setOf(NavTab.DISCOVERY.id), cleaned)
    }

    @Test
    fun fallback_whenCurrentTabHidden() {
        assertEquals(
            NavTab.HOME.route,
            NavTabPolicy.fallbackRoute(NavTab.DISCOVERY.route, setOf(NavTab.DISCOVERY.id)),
        )
    }

    @Test
    fun fallback_isNullWhenVisible() {
        assertNull(NavTabPolicy.fallbackRoute(NavTab.DISCOVERY.route, emptySet()))
    }

    @Test
    fun fallback_ignoresNonTabRoutes() {
        // 文件库、详情页等非页签路由不受影响：它们本来就不在底栏里
        assertNull(NavTabPolicy.fallbackRoute("file_viewer/images", setOf(NavTab.DISCOVERY.id)))
    }
}
