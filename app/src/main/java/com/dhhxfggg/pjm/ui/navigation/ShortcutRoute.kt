package com.dhhxfggg.pjm.ui.navigation

/**
 * 桌面快捷方式的路由解析（纯函数，不依赖 Android，可直接单测）。
 *
 * 快捷方式在 `res/xml/shortcuts.xml` 里用 data URI 传路由：
 *
 * ```
 * android:data="pjm://shortcut/cabinet"
 * ```
 *
 * 读 Intent extra 里的 shortcutId 是错的：系统给静态快捷方式注入的是
 * `Intent.EXTRA_SHORTCUT_ID`，键名根本对不上 —— 那段路由永远不会生效，
 * 点快捷方式只会打开主界面（#6）。所以路由从 data URI 解析。
 *
 * 这里不直接用 `android.net.Uri`：它在纯 JVM 单测里是「未实现」的桩，
 * 解析逻辑必须能在普通单测里断言，因此手工按 scheme/host/path 切分。
 */
object ShortcutRoute {
    /** 快捷方式专用的 scheme，避免与 content/file 的外部 Intent 混淆 */
    const val SCHEME = "pjm"

    /** 固定 host：`pjm://shortcut/<动作>` */
    const val HOST = "shortcut"

    /** 动作：打开文件柜（其他分类） */
    const val ACTION_CABINET = "cabinet"

    /** 动作：立即开始混淆文件 */
    const val ACTION_ENCRYPT = "encrypt"

    /** 生成快捷方式用的 data URI */
    fun dataUri(action: String): String = SCHEME + "://" + HOST + "/" + action

    /**
     * 从 data URI 里取出动作名。
     *
     * @return `cabinet` / `encrypt`；不是快捷方式 URI 或动作不认识时返回 null
     */
    fun parse(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        if (!trimmed.substring(0, schemeEnd).equals(SCHEME, ignoreCase = true)) return null
        val rest = trimmed.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        if (slash < 0) return null
        if (!rest.substring(0, slash).equals(HOST, ignoreCase = true)) return null
        // 去掉查询串与结尾斜杠：pjm://shortcut/cabinet/ 与 pjm://shortcut/cabinet?x=1 都算同一个动作
        val action =
            rest
                .substring(slash + 1)
                .substringBefore('?')
                .substringBefore('#')
                .trim('/')
                .lowercase()
        return action.takeIf { it == ACTION_CABINET || it == ACTION_ENCRYPT }
    }
}
