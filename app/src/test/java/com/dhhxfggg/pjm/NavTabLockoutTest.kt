package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.navigation.NavTab
import com.dhhxfggg.pjm.ui.navigation.NavTabPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页被隐藏导致用户无法改回来的回归测试。
 *
 * 真实事故：老版本允许把「设置」页签收起。收起后底栏没有设置入口，
 * 而应用里不存在第二条通往设置页的路径（没有深链接、没有其他页面入口），
 * 用户被永久锁在主页，连「取消隐藏」这个操作都没法执行。
 */
class NavTabLockoutTest {
    @Test
    fun settingsIsPinned() {
        assertTrue(NavTab.SETTINGS in NavTabPolicy.PINNED)
    }

    @Test
    fun hidingSettingsHasNoEffect() {
        val visible = NavTabPolicy.visibleTabs(setOf(NavTab.SETTINGS.id))
        assertTrue("设置页必须依旧可见", NavTab.SETTINGS in visible)
    }

    @Test
    fun staleHiddenSettingsIsSanitized() {
        // 老版本存下来的脏值：升级后读取时必须被清掉，
        // 否则设置页的开关显示「已关闭」而页面其实可见，状态自相矛盾。
        assertEquals(emptySet<String>(), NavTabPolicy.sanitize(setOf(NavTab.SETTINGS.id)))
    }

    @Test
    fun legitimateHiddenTabSurvivesSanitize() {
        assertEquals(
            setOf(NavTab.DISCOVERY.id),
            NavTabPolicy.sanitize(setOf(NavTab.DISCOVERY.id, NavTab.SETTINGS.id, NavTab.HOME.id)),
        )
    }

    @Test
    fun fallbackNeverTargetsHiddenSettings() {
        // 即使配置里写了隐藏 settings，也不该把用户从 settings 弹走
        assertEquals(null, NavTabPolicy.fallbackRoute(NavTab.SETTINGS.route, setOf(NavTab.SETTINGS.id)))
    }
}
