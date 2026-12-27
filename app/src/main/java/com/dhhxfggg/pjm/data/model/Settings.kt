package com.dhhxfggg.pjm.data.model

import com.dhhxfggg.pjm.domain.util.SettingKeys

/**
 * 应用设置的键名常量与设置快照 [AppSettings]。
 *
 * ### 键名的唯一所有者是 [SettingKeys]
 *
 * 这里的常量是**派生**的：`SettingKeys` 里登记了每个设置项的键名与类型，
 * 这里是给界面用的字符串别名。
 *
 * 为什么不直接删掉这些常量：界面层到处在用 `Settings.KEY_THEME`，
 * 改名会牵动几十处。保留派生别名，既不重复定义，也不影响既有调用点。
 *
 * 新增一个设置项：**只改 [SettingKeys]**（那里是唯一所有者），
 * 这里的别名与 `SettingsManager` 的键、界面的分派全部自动生效。
 */
object Settings {
    /** 主题设置键 (system, light, dark) */
    val KEY_THEME = SettingKeys.THEME.name

    /** 应用内语言 (system, zh-CN, en) */
    val KEY_APP_LANGUAGE = SettingKeys.APP_LANGUAGE.name

    /** 是否启用自定义背景 */
    val KEY_CUSTOM_BACKGROUND_ENABLED = SettingKeys.CUSTOM_BACKGROUND_ENABLED.name

    /** 自定义背景的 URI */
    val KEY_CUSTOM_BACKGROUND_URI = SettingKeys.CUSTOM_BACKGROUND_URI.name

    /** 背景不透明度 (0.0 - 1.0) */
    val KEY_BACKGROUND_OPACITY = SettingKeys.BACKGROUND_OPACITY.name

    /** 全局 UI 缩放系数 (1.0 为默认) */
    val KEY_GLOBAL_UI_SCALE = SettingKeys.GLOBAL_UI_SCALE.name

    /** AI 版块文字放大倍数 (1.0 为默认) */
    val KEY_AI_FONT_SCALE = SettingKeys.AI_FONT_SCALE.name

    /** 文件查看模式 (grid, list) */
    val KEY_FILE_VIEW_MODE = SettingKeys.FILE_VIEW_MODE.name

    /** 网格布局列数 */
    val KEY_GRID_SPAN_COUNT = SettingKeys.GRID_SPAN_COUNT.name

    /** 存入后是否自动删除源文件 */
    val KEY_AUTO_DELETE_ORIGINAL = SettingKeys.AUTO_DELETE_ORIGINAL.name

    /** 是否启用压缩包自动提取 */
    val KEY_ARCHIVE_AUTO_EXTRACTION = SettingKeys.ARCHIVE_AUTO_EXTRACTION.name

    /** Bili 下载根目录 URI */
    val KEY_BILI_ROOT_URI = SettingKeys.BILI_ROOT_URI.name

    /** Bili 导入后是否自动清理缓存 */
    val KEY_BILI_AUTO_DELETE = SettingKeys.BILI_AUTO_DELETE.name

    /** Bili 已合并视频导入后是否删除源文件 */
    val KEY_BILI_MERGED_AUTO_DELETE = SettingKeys.BILI_MERGED_AUTO_DELETE.name

    /** 预测性返回手势（返回时先预览上一页） */
    val KEY_PREDICTIVE_BACK = SettingKeys.PREDICTIVE_BACK.name

    /** 发现页默认分类（images / videos / bili_videos / audios） */
    val KEY_DISCOVERY_DEFAULT_MODE = SettingKeys.DISCOVERY_DEFAULT_MODE.name

    /** 首页库封面：是否显示随机封面图 */
    val KEY_COVER_ENABLED = SettingKeys.COVER_ENABLED.name

    /** 首页库封面刷新节奏（daily = 每日一换，each = 每次一换） */
    val KEY_COVER_REFRESH = SettingKeys.COVER_REFRESH.name

    /**
     * 被用户收起的底部页签 id，逗号分隔（见 NavTab.id）。
     *
     * 存「隐藏了什么」而不是「显示了什么」：以后新增页面默认就是可见的，
     * 老用户不会因为升级而发现新功能凭空消失。
     */
    val KEY_HIDDEN_NAV_TABS = SettingKeys.HIDDEN_NAV_TABS.name

    /** 状态栏常驻小图标（按需手动开启） */
    val KEY_STATUS_BAR_ICON_ENABLED = SettingKeys.STATUS_BAR_ICON_ENABLED.name

    /** 空闲时预计算查重 MD5 哈希 */
    val KEY_IDLE_HASH_PRECOMPUTE = SettingKeys.IDLE_HASH_PRECOMPUTE.name

    /** 设置的内存快照；各字段默认值即首次安装时的行为 */
    @androidx.compose.runtime.Immutable
    data class AppSettings(
        val theme: String = "system",
        /** 应用内语言：system = 跟随系统，zh-CN = 简体中文，en = English */
        val appLanguage: String = "system",
        val isCustomBackgroundEnabled: Boolean = false,
        val customBackgroundUri: String? = null,
        val backgroundOpacity: Float = 1.0f,
        val globalUiScale: Float = 1.0f,
        /** AI 版块文字放大倍数；只影响「读的东西」，不放大卡片与图标 */
        val aiFontScale: Float = 1.0f,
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
        val statusBarIconEnabled: Boolean = false,
        val idleHashPrecompute: Boolean = false,
    )
}
