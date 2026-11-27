package com.dhhxfggg.pjm.ui.navigation

import com.dhhxfggg.pjm.R

/**
 * 底部导航的可配置页签。
 *
 * 为什么要单独建模：现在只有主页/发现/设置三个，但功能页会越来越多。
 * 如果底栏继续硬编码这三项，加第四个页面就只能改 UI 代码；用户不想看的页面也没法收起来。
 * 所以把「有哪些页签」集中到这里，底栏按设置过滤后渲染，加页面只需要在这里加一行。
 *
 * @param id 持久化用的稳定标识（**不要**用 ordinal 或 route，改名/改路由会让设置失配）
 * @param route 目标路由，必须与 [Screen] 里对应的 route 一致
 * @param labelRes 页签文案
 */
enum class NavTab(
    val id: String,
    val route: String,
    val labelRes: Int,
) {
    HOME("home", Screen.Main.route, R.string.nav_home),
    DISCOVERY("discovery", Screen.Discovery.route, R.string.nav_discovery),
    SETTINGS("settings", Screen.Settings.route, R.string.nav_settings),
    ;

    companion object {
        fun ofRoute(route: String?): NavTab? = entries.firstOrNull { it.route == route }

        fun ofId(id: String): NavTab? = entries.firstOrNull { it.id == id }
    }
}

/**
 * 底栏页签的可见性判定（纯逻辑，便于单测）。
 *
 * 三条不变式：
 * 1. [NavTab.HOME] 永远可见 —— 它是整个应用的入口，藏掉等于把用户关在当前页；
 * 2. 未知 id 一律忽略（旧版本写入的键、手工改坏的偏好都不该让底栏空掉）；
 * 3. 只剩一个页签时依然显示：底栏是「当前位置」的唯一提示，藏掉会让用户失去方向感。
 */
internal object NavTabPolicy {
    /** 永远不能被隐藏的页签 */
    val PINNED: Set<NavTab> = setOf(NavTab.HOME)

    /** 按「已隐藏的 id 集合」算出实际可见的页签（保持 [NavTab] 的声明顺序） */
    fun visibleTabs(hiddenIds: Set<String>): List<NavTab> {
        val hidden = hiddenIds.mapNotNull { NavTab.ofId(it) }.toSet() - PINNED
        return NavTab.entries.filter { it !in hidden }
    }

    /** 某页签当前是否可以显示 */
    fun isVisible(
        tab: NavTab,
        hiddenIds: Set<String>,
    ): Boolean = tab !in (hiddenIds.mapNotNull { NavTab.ofId(it) }.toSet() - PINNED)

    /**
     * 当前路由被隐藏时应该回落到的路由。
     *
     * 用户正停在发现页、又在设置里把发现页关掉：不回落的话这一页会变成「孤岛」——
     * 底栏没有它的入口，只能靠返回键退出。这里统一回落到主页。
     *
     * @return 需要跳转的目标路由；不需要跳转时返回 null
     */
    fun fallbackRoute(
        currentRoute: String?,
        hiddenIds: Set<String>,
    ): String? {
        val tab = NavTab.ofRoute(currentRoute) ?: return null
        return if (isVisible(tab, hiddenIds)) null else NavTab.HOME.route
    }
}
