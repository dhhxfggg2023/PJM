package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.SettingKey
import com.dhhxfggg.pjm.domain.util.SettingKeys
import com.dhhxfggg.pjm.domain.util.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-6 守卫：设置键的**唯一所有者**是 [SettingKeys]。
 *
 * ### 为什么要有这个守卫
 *
 * 每个设置项的「事实」（键名 + 类型）必须只在一处定义。
 * 以前它散在三个文件里，新增一个要改三处，漏一处**不会编译失败**：
 * - 只加在 `Settings.kt` → 设置项根本不存在（历史上 `KEY_CUSTOM_FONT_URI` 就是这样）；
 * - 只加在 `SettingsManager.kt` → 界面拿不到键；
 * - 漏了 `SettingsViewModel` 的分派表 → 界面上「开关点了自己弹回去」。
 *
 * 现在 [SettingKeys] 是唯一所有者，其余全部派生。
 * 这个测试锁住「派生关系没有走偏」。
 */
class SettingsKeyConsistencyTest {
    @Test
    fun everySettingKeyIsRegisteredExactlyOnce() {
        // 登记表里的键名必须互不相同 —— 重复的话两个设置项会写进同一个 DataStore 键
        val names = SettingKeys.all.map { it.name }
        assertEquals(
            "设置键名必须互不相同",
            names.size,
            names.distinct().size,
        )
    }

    @Test
    fun settingsConstantsAreDerivedFromTheRegistry() {
        // Settings.kt 里的常量是派生别名，必须与登记表逐字一致。
        val declared =
            mapOf(
                Settings.KEY_THEME to SettingKeys.THEME,
                Settings.KEY_APP_LANGUAGE to SettingKeys.APP_LANGUAGE,
                Settings.KEY_CUSTOM_BACKGROUND_ENABLED to SettingKeys.CUSTOM_BACKGROUND_ENABLED,
                Settings.KEY_CUSTOM_BACKGROUND_URI to SettingKeys.CUSTOM_BACKGROUND_URI,
                Settings.KEY_BACKGROUND_OPACITY to SettingKeys.BACKGROUND_OPACITY,
                Settings.KEY_GLOBAL_UI_SCALE to SettingKeys.GLOBAL_UI_SCALE,
                Settings.KEY_FILE_VIEW_MODE to SettingKeys.FILE_VIEW_MODE,
                Settings.KEY_GRID_SPAN_COUNT to SettingKeys.GRID_SPAN_COUNT,
                Settings.KEY_AUTO_DELETE_ORIGINAL to SettingKeys.AUTO_DELETE_ORIGINAL,
                Settings.KEY_ARCHIVE_AUTO_EXTRACTION to SettingKeys.ARCHIVE_AUTO_EXTRACTION,
                Settings.KEY_BILI_ROOT_URI to SettingKeys.BILI_ROOT_URI,
                Settings.KEY_BILI_AUTO_DELETE to SettingKeys.BILI_AUTO_DELETE,
                Settings.KEY_BILI_MERGED_AUTO_DELETE to SettingKeys.BILI_MERGED_AUTO_DELETE,
                Settings.KEY_PREDICTIVE_BACK to SettingKeys.PREDICTIVE_BACK,
                Settings.KEY_DISCOVERY_DEFAULT_MODE to SettingKeys.DISCOVERY_DEFAULT_MODE,
                Settings.KEY_COVER_ENABLED to SettingKeys.COVER_ENABLED,
                Settings.KEY_COVER_REFRESH to SettingKeys.COVER_REFRESH,
                Settings.KEY_HIDDEN_NAV_TABS to SettingKeys.HIDDEN_NAV_TABS,
                Settings.KEY_STATUS_BAR_ICON_ENABLED to SettingKeys.STATUS_BAR_ICON_ENABLED,
                Settings.KEY_IDLE_HASH_PRECOMPUTE to SettingKeys.IDLE_HASH_PRECOMPUTE,
            )
        declared.forEach { (alias, registered) ->
            assertEquals(
                "Settings 的常量必须与登记表一致",
                registered.name,
                alias,
            )
        }
    }

    @Test
    fun everyRegisteredKeyIsReachableByName() {
        // 每个登记的键都必须能按名字查到 —— 界面的通用写入路径靠它
        SettingKeys.all.forEach { key ->
            assertNotNull(
                "按名字查不到设置项：" + key.name,
                SettingKeys.byName(key.name),
            )
            assertEquals(
                "按名字查到的必须是同一个键对象",
                key.name,
                SettingKeys.byName(key.name)!!.name,
            )
        }
    }

    @Test
    fun unknownKeyNameIsNotFound() {
        // 未知键必须返回 null，让调用方能报「未知设置项」而不是静默忽略
        assertEquals(null, SettingKeys.byName("no_such_setting_key"))
    }

    @Test
    fun settingsManagerKeysAreTheSameObjects() {
        // SettingsManager 的常量是同一个对象的别名 —— 不存在第二份定义
        assertTrue(SettingsManager.KEY_THEME === SettingKeys.THEME)
        assertTrue(SettingsManager.KEY_HIDDEN_NAV_TABS === SettingKeys.HIDDEN_NAV_TABS)
        assertTrue(SettingsManager.KEY_GRID_SPAN_COUNT === SettingKeys.GRID_SPAN_COUNT)
    }

    @Test
    fun eachKeyCarriesItsOwnType() {
        // 类型由键自己带着 —— 通用写入路径不需要再判断「这个键是布尔还是字符串」
        assertTrue(SettingKeys.THEME is SettingKey.StrKey)
        assertTrue(SettingKeys.AUTO_DELETE_ORIGINAL is SettingKey.BoolKey)
        assertTrue(SettingKeys.GRID_SPAN_COUNT is SettingKey.IntKey)
        assertTrue(SettingKeys.BACKGROUND_OPACITY is SettingKey.FloatKey)
    }
}
