package com.dhhxfggg.pjm.ui.screen

import com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersNavState

/**
 * 插件页「进入模型服务」的导航回调。
 *
 * 单独放一个文件不是为复用，而是为行数：SettingsScreen 已顶到类大小基线的
 * 793 行，把这段 lambda 展开成多行就会触发棘轮；而它是纯导航 glue，
 * 本身没有理由占着编排页的行数。
 */
internal fun openPluginProviderProfile(
    nav: AiProvidersNavState,
    onNavigate: () -> Unit,
): (String) -> Unit =
    { id ->
        nav.detailId = id
        onNavigate()
    }
