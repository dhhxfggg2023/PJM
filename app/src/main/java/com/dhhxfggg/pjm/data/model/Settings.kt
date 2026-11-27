package com.dhhxfggg.pjm.data.model

/**
 * 应用设置的键名常量与设置快照 [AppSettings]。
 *
 * 键名与 SettingsManager 的持久化读写一一对应，改动须同步迁移逻辑。
 */
object Settings {
    /** 主题设置键 (system, light, dark) */
    const val KEY_THEME = "theme"

    /** 是否启用 Android 12+ 壁纸动态取色（Material You）；关闭后使用内置海洋蓝莫兰迪配色 */
    const val KEY_DYNAMIC_COLOR = "dynamic_color"

    /** 是否启用自定义背景 */
    const val KEY_CUSTOM_BACKGROUND_ENABLED = "custom_background_enabled"

    /** 自定义背景的 URI */
    const val KEY_CUSTOM_BACKGROUND_URI = "custom_background_uri"

    /** 背景不透明度 (0.0 - 1.0) */
    const val KEY_BACKGROUND_OPACITY = "background_opacity"

    /** 全局 UI 缩放系数 (1.0 为默认) */
    const val KEY_GLOBAL_UI_SCALE = "global_ui_scale"

    /** 自定义字体 URI */
    const val KEY_CUSTOM_FONT_URI = "custom_font_uri"

    /** 文件查看模式 (grid, list) */
    const val KEY_FILE_VIEW_MODE = "file_view_mode"

    /** 网格布局列数 */
    const val KEY_GRID_SPAN_COUNT = "grid_span_count"

    /** 存入后是否自动删除源文件 */
    const val KEY_AUTO_DELETE_ORIGINAL = "auto_delete_original"

    /** 是否启用压缩包自动提取 */
    const val KEY_ARCHIVE_AUTO_EXTRACTION = "archive_auto_extraction"

    /** Bili 下载根目录 URI */
    const val KEY_BILI_ROOT_URI = "bili_root_uri"

    /** Bili 导入后是否自动清理缓存 */
    const val KEY_BILI_AUTO_DELETE = "bili_auto_delete"

    /** Bili 已合并视频导入后是否删除源文件 */
    const val KEY_BILI_MERGED_AUTO_DELETE = "bili_merged_auto_delete"

    /** 预测性返回手势（返回时先预览上一页） */
    const val KEY_PREDICTIVE_BACK = "predictive_back_gesture"

    /** 发现页默认分类（images / videos / bili_videos / audios） */
    const val KEY_DISCOVERY_DEFAULT_MODE = "discovery_default_mode"

    /** 首页库封面：是否显示随机封面图 */
    const val KEY_COVER_ENABLED = "library_cover_enabled"

    /** 首页库封面刷新节奏（daily = 每日一换，each = 每次一换） */
    const val KEY_COVER_REFRESH = "library_cover_refresh"

    /**
     * 被用户收起的底部页签 id，逗号分隔（见 NavTab.id）。
     *
     * 存「隐藏了什么」而不是「显示了什么」：以后新增页面默认就是可见的，
     * 老用户不会因为升级而发现新功能凭空消失。
     */
    const val KEY_HIDDEN_NAV_TABS = "hidden_nav_tabs"

    /** 设置的内存快照；各字段默认值即首次安装时的行为 */
    data class AppSettings(
        val theme: String = "system",
        val isDynamicColorEnabled: Boolean = true,
        val isCustomBackgroundEnabled: Boolean = false,
        val customBackgroundUri: String? = null,
        val backgroundOpacity: Float = 1.0f,
        val globalUiScale: Float = 1.0f,
        val fileViewMode: String = "grid",
        val gridSpanCount: Int = 2,
        val autoDeleteOriginal: Boolean = false,
        val isArchiveAutoExtractionEnabled: Boolean = true,
        val isMigrationDone: Boolean = false,
        val biliRootUri: String? = null,
        val biliAutoDelete: Boolean = false,
        val biliMergedAutoDelete: Boolean = false,
        val predictiveBackEnabled: Boolean = true,
        val discoveryDefaultMode: String = "bili_videos",
        val coverEnabled: Boolean = true,
        val coverRefresh: String = "each",
        /** 被收起的底部页签 id 集合；主页永远可见，不在此列 */
        val hiddenNavTabs: Set<String> = emptySet(),
    )
}
