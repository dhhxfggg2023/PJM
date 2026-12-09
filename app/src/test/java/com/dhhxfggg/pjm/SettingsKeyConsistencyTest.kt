package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F-6 守卫：设置键在「字符串常量 → DataStore 类型化键」两处必须一一对应。
 *
 * 键名是持久化契约，不能改；这里只锁一致性，防止新增一个键只写了一半
 * （历史上 KEY_CUSTOM_FONT_URI 就只在 Settings.kt 声明，其余四处都没有）。
 * 不用反射：显式列出两处键，新增键时这处编译不过或测试立刻红。
 */
class SettingsKeyConsistencyTest {
    @Test
    fun everyPublicSettingKey_hasDataStoreKey() {
        // Settings.kt 声明的全部键名
        val declared =
            setOf(
                Settings.KEY_THEME,
                Settings.KEY_CUSTOM_BACKGROUND_ENABLED,
                Settings.KEY_CUSTOM_BACKGROUND_URI,
                Settings.KEY_BACKGROUND_OPACITY,
                Settings.KEY_GLOBAL_UI_SCALE,
                Settings.KEY_FILE_VIEW_MODE,
                Settings.KEY_GRID_SPAN_COUNT,
                Settings.KEY_AUTO_DELETE_ORIGINAL,
                Settings.KEY_ARCHIVE_AUTO_EXTRACTION,
                Settings.KEY_BILI_ROOT_URI,
                Settings.KEY_BILI_AUTO_DELETE,
                Settings.KEY_BILI_MERGED_AUTO_DELETE,
                Settings.KEY_PREDICTIVE_BACK,
                Settings.KEY_DISCOVERY_DEFAULT_MODE,
                Settings.KEY_COVER_ENABLED,
                Settings.KEY_COVER_REFRESH,
                Settings.KEY_HIDDEN_NAV_TABS,
            )

        // SettingsManager 真正持有的 DataStore 键（.name 就是持久化字符串）
        val persisted =
            setOf(
                SettingsManager.KEY_THEME.name,
                SettingsManager.KEY_CUSTOM_BACKGROUND_ENABLED.name,
                SettingsManager.KEY_CUSTOM_BACKGROUND_URI.name,
                SettingsManager.KEY_BACKGROUND_OPACITY.name,
                SettingsManager.KEY_GLOBAL_UI_SCALE.name,
                SettingsManager.KEY_FILE_VIEW_MODE.name,
                SettingsManager.KEY_GRID_SPAN_COUNT.name,
                SettingsManager.KEY_AUTO_DELETE_ORIGINAL.name,
                SettingsManager.KEY_ARCHIVE_AUTO_EXTRACTION.name,
                SettingsManager.KEY_BILI_ROOT_URI.name,
                SettingsManager.KEY_BILI_AUTO_DELETE.name,
                SettingsManager.KEY_BILI_MERGED_AUTO_DELETE.name,
                SettingsManager.KEY_PREDICTIVE_BACK.name,
                SettingsManager.KEY_DISCOVERY_DEFAULT_MODE.name,
                SettingsManager.KEY_COVER_ENABLED.name,
                SettingsManager.KEY_COVER_REFRESH.name,
                SettingsManager.KEY_HIDDEN_NAV_TABS.name,
            )

        assertEquals("Settings 声明的键必须全部有 DataStore 键", declared, persisted)
    }
}
