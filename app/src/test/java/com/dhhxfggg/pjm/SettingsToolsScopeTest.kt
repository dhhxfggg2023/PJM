package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.ai.tool.AiWritableSettings
import com.dhhxfggg.pjm.domain.util.SettingKeys
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 可写设置的白名单守卫。
 *
 * 白名单本身由 [AiWritableSettings] 唯一定义 —— 这里不再复制一份集合。
 * 本测试守住的是边界：登记的设置项里，只有清单里的那些能改；
 * 尤其「目录授权 / 隐藏页签 / 会删文件的开关」必须始终留在清单外。
 */
class SettingsToolsScopeTest {
    /** 清单里的每项键都必须真实登记，拼错的键名会让「可改」变成空谈。 */
    @Test
    fun everyWritableKeyIsActuallyRegistered() {
        AiWritableSettings.all.forEach { spec ->
            assertTrue(
                "可写清单里的键未登记：" + spec.key,
                SettingKeys.byName(spec.key) != null,
            )
        }
    }

    /** 不该给 AI 改的设置项 —— 每个都要有理由。 */
    private val notAiWritable =
        mapOf(
            Settings.KEY_HIDDEN_NAV_TABS to "界面布局是用户的偏好，不该由模型改",
            Settings.KEY_BILI_ROOT_URI to "目录授权涉及系统权限，不该由模型改",
            Settings.KEY_BILI_AUTO_DELETE to "会连带删除缓存文件，属于破坏性操作",
            Settings.KEY_BILI_MERGED_AUTO_DELETE to "会连带删除源文件，属于破坏性操作",
        )

    @Test
    fun everyUiOperableHarmlessSettingIsWritable() {
        // 这些设置 UI 上能点、且没有副作用，AI 必须也能做。
        val writable = AiWritableSettings.all.map { it.key }.toSet()
        listOf(
            Settings.KEY_THEME,
            Settings.KEY_GLOBAL_UI_SCALE,
            Settings.KEY_AI_FONT_SCALE,
            Settings.KEY_FILE_VIEW_MODE,
            Settings.KEY_GRID_SPAN_COUNT,
            Settings.KEY_AUTO_DELETE_ORIGINAL,
            Settings.KEY_ARCHIVE_AUTO_EXTRACTION,
            Settings.KEY_PREDICTIVE_BACK,
            Settings.KEY_DISCOVERY_DEFAULT_MODE,
            Settings.KEY_COVER_ENABLED,
            Settings.KEY_COVER_REFRESH,
        ).forEach { key ->
            assertTrue("UI 能改的无害设置，AI 也应能改：$key", key in writable)
        }
    }

    @Test
    fun aiWritableSetDoesNotContainForbiddenKeys() {
        val writable = AiWritableSettings.all.map { it.key }.toSet()
        notAiWritable.keys.forEach { key ->
            assertTrue(
                "AI 不该能改这个设置项：" + key,
                key !in writable,
            )
        }
    }

    @Test
    fun everyForbiddenKeyIsActuallyRegistered() {
        notAiWritable.keys.forEach { key ->
            assertTrue(
                "不可写清单里的键未登记：" + key,
                SettingKeys.byName(key) != null,
            )
        }
    }
}
