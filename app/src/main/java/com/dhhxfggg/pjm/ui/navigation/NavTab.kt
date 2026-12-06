package com.dhhxfggg.pjm.ui.navigation

import com.dhhxfggg.pjm.R

/**
 * 底部导航的可配置页签。
 *
 * 为什么要单独建模：功能页会越来越多。
 * 如果底栏继续硬编码这几项，加第四个页面就只能改 UI 代码；用户不想看的页面也没法收起来。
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
    CHAT("chat", Screen.Chat.route, R.string.nav_chat),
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
 * 1. [PINNED] 里的页签永远可见；
 * 2. 未知 id 一律忽略（旧版本写入的键、手工改坏的偏好都不该让底栏空掉）；
 * 3. 只剩一个页签时依然显示：底栏是「当前位置」的唯一提示，藏掉会让用户失去方向感。
 */
internal object NavTabPolicy {
    /**
     * 永远不能被隐藏的页签。
     *
     * 设置页必须钉死：它是「取消隐藏」的唯一入口，藏掉之后用户没有任何办法改回来 ——
     * 应用里不存在第二条通往设置页的路径（没有深链接、没有别的页面入口），
     * 等于把自己锁死在主页。这不是偏好问题，是可用性底线。
     */
    val PINNED: Set<NavTab> = setOf(NavTab.HOME, NavTab.SETTINGS)

    /** 按「已隐藏的 id 集合」算出实际可见的页签（保持 [NavTab] 的声明顺序） */
    fun visibleTabs(hiddenIds: Set<String>): List<NavTab> = NavTab.entries.filter { isVisible(it, hiddenIds) }

    /**
     * 把已存配置收敛到合法取值：剔除 [PINNED] 与无法识别的 id。
     *
     * 老版本允许隐藏设置页，那些用户升级后会带着「设置被隐藏」的旧配置进来。
     * 只改 [visibleTabs] 的判定还不够 —— 设置页里的开关仍会显示成「已关闭」，
     * 用户打开设置看到的却是开着的，状态自相矛盾。所以要在读取时就把脏值清掉。
     */
    fun sanitize(hiddenIds: Set<String>): Set<String> =
        hiddenIds
            .mapNotNull { NavTab.ofId(it) }
            .filterNot { it in PINNED }
            .map { it.id }
            .toSet()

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
