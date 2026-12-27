package com.dhhxfggg.pjm.domain.util

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * 一个设置项：**键名 + 类型**，两者绑在一起。
 *
 * ### 为什么要有这个类型
 *
 * 以前每个设置项的「事实」散在三处：
 * 1. `data/model/Settings.kt` —— 键名字符串常量；
 * 2. `domain/util/SettingsManager.kt` —— 带类型的 DataStore 键；
 * 3. `ui/viewmodel/SettingsViewModel.kt` —— `when (key)` 分派表。
 *
 * 新增一个设置要改三处，漏一处不会编译失败 ——
 * 表现是「开关点了自己弹回去」或「设置写了但读不出来」。
 *
 * 现在[SettingKey] 把「键名 + 类型」合成**一个对象**，并由 [SettingKeys] 统一登记。
 * 键名与类型只有一个所有者。
 *
 * ### 键名不能改
 *
 * DataStore 里的键名是**已落盘的数据**。改了名字，老用户的设置就「消失」了
 * （表现为回到默认值）。所以这里的字面量必须与历史一致。
 */
sealed class SettingKey<T>(
    /** DataStore 里的键名；与历史一致，改名等于丢设置 */
    val name: String,
) {
    /** 取值；类型不符时返回 null（调用方据此报「类型不匹配」） */
    abstract fun read(prefs: Preferences): T?

    /** 写入 */
    abstract fun write(
        prefs: MutablePreferences,
        value: T,
    )

    /** 布尔 */
    class BoolKey(
        name: String,
    ) : SettingKey<Boolean>(name) {
        private val key = booleanPreferencesKey(name)

        override fun read(prefs: Preferences): Boolean? = prefs[key]

        override fun write(
            prefs: MutablePreferences,
            value: Boolean,
        ) {
            prefs[key] = value
        }
    }

    /** 字符串；null 表示「删除这个键」 */
    class StrKey(
        name: String,
    ) : SettingKey<String?>(name) {
        private val key = stringPreferencesKey(name)

        override fun read(prefs: Preferences): String? = prefs[key]

        override fun write(
            prefs: MutablePreferences,
            value: String?,
        ) {
            if (value == null) {
                prefs.remove(key)
            } else {
                prefs[key] = value
            }
        }
    }

    /** 整数 */
    class IntKey(
        name: String,
    ) : SettingKey<Int>(name) {
        private val key = intPreferencesKey(name)

        override fun read(prefs: Preferences): Int? = prefs[key]

        override fun write(
            prefs: MutablePreferences,
            value: Int,
        ) {
            prefs[key] = value
        }
    }

    /** 浮点 */
    class FloatKey(
        name: String,
    ) : SettingKey<Float>(name) {
        private val key = floatPreferencesKey(name)

        override fun read(prefs: Preferences): Float? = prefs[key]

        override fun write(
            prefs: MutablePreferences,
            value: Float,
        ) {
            prefs[key] = value
        }
    }
}

/**
 * 从偏好里读一个设置项。
 *
 * 类型不符时返回 null —— 调用方据此报「类型不匹配」，
 * 而不是默默写入一个别的值。
 */
fun <T> Preferences.read(key: SettingKey<T>): T? = key.read(this)

/**
 * 全部设置项的登记表 —— **每个设置项在这里出现一次**。
 *
 * 界面要读写某个设置时，用 `SettingKeys.byName(key)` 拿到带类型的键，
 * 不再自己写 `when (key)` 分派。
 *
 * 新增一个设置项：**只在这里加一行**，其余地方自动生效。
 */
object SettingKeys {
    val THEME = SettingKey.StrKey("theme")

    /**
     * 应用内语言：system = 跟随系统，zh-CN = 简体中文，en = English。
     * 只存用户选择，真正的 locale 由系统 LocaleManager（API 33+）或配置包装生效。
     */
    val APP_LANGUAGE = SettingKey.StrKey("app_language")

    val CUSTOM_BACKGROUND_ENABLED = SettingKey.BoolKey("custom_background_enabled")

    val CUSTOM_BACKGROUND_URI = SettingKey.StrKey("custom_background_uri")

    val BACKGROUND_OPACITY = SettingKey.FloatKey("background_opacity")

    val GLOBAL_UI_SCALE = SettingKey.FloatKey("global_ui_scale")

    /**
     * AI 版块的文字放大倍数（1.0 = 设计稿原尺寸）。
     *
     * 与 [GLOBAL_UI_SCALE] 是两件事：全局缩放会连卡片、图标、按钮一起放大，
     * 而这里只放大**读的东西**（回答正文、气泡、错误提示、输入框）。
     * 用户「字太小看不清」时通常只想调这个，不想整个界面变大。
     */
    val AI_FONT_SCALE = SettingKey.FloatKey("ai_font_scale")

    val FILE_VIEW_MODE = SettingKey.StrKey("file_view_mode")

    val GRID_SPAN_COUNT = SettingKey.IntKey("grid_span_count")

    val AUTO_DELETE_ORIGINAL = SettingKey.BoolKey("auto_delete_original")

    val ARCHIVE_AUTO_EXTRACTION = SettingKey.BoolKey("archive_auto_extraction")

    val BILI_ROOT_URI = SettingKey.StrKey("bili_root_uri")

    val BILI_AUTO_DELETE = SettingKey.BoolKey("bili_auto_delete")

    val BILI_MERGED_AUTO_DELETE = SettingKey.BoolKey("bili_merged_auto_delete")

    val PREDICTIVE_BACK = SettingKey.BoolKey("predictive_back_gesture")

    val DISCOVERY_DEFAULT_MODE = SettingKey.StrKey("discovery_default_mode")

    val COVER_ENABLED = SettingKey.BoolKey("library_cover_enabled")

    val COVER_REFRESH = SettingKey.StrKey("library_cover_refresh")

    /** 被收起的底部页签 id（逗号分隔，见 NavTab.id） */
    val HIDDEN_NAV_TABS = SettingKey.StrKey("hidden_nav_tabs")

    /** 状态栏常驻小图标（按需手动开启的静默通知） */
    val STATUS_BAR_ICON_ENABLED = SettingKey.BoolKey("status_bar_icon_enabled")

    /** 空闲时预计算查重用的 MD5 哈希（contentHash） */
    val IDLE_HASH_PRECOMPUTE = SettingKey.BoolKey("idle_hash_precompute")

    /** 全部设置项（供遍历与校验用） */
    val all: List<SettingKey<*>> =
        listOf(
            THEME,
            APP_LANGUAGE,
            CUSTOM_BACKGROUND_ENABLED,
            CUSTOM_BACKGROUND_URI,
            BACKGROUND_OPACITY,
            GLOBAL_UI_SCALE,
            AI_FONT_SCALE,
            FILE_VIEW_MODE,
            GRID_SPAN_COUNT,
            AUTO_DELETE_ORIGINAL,
            ARCHIVE_AUTO_EXTRACTION,
            BILI_ROOT_URI,
            BILI_AUTO_DELETE,
            BILI_MERGED_AUTO_DELETE,
            PREDICTIVE_BACK,
            DISCOVERY_DEFAULT_MODE,
            COVER_ENABLED,
            COVER_REFRESH,
            HIDDEN_NAV_TABS,
            STATUS_BAR_ICON_ENABLED,
            IDLE_HASH_PRECOMPUTE,
        )

    private val byName: Map<String, SettingKey<*>> = all.associateBy { it.name }

    /**
     * 按键名查设置项；未知键返回 null。
     *
     * 界面用这个替代手写的 `when (key)` 分派表：
     * 类型由键自己带着，写入时不需要再判断「这个键是布尔还是字符串」。
     */
    fun byName(name: String): SettingKey<*>? = byName[name]
}
