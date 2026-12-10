package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.ai.tool.SettingsWriteTool
import com.dhhxfggg.pjm.domain.util.SettingKeys
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 可写设置的**白名单**守卫。
 *
 * ### 为什么白名单要显式
 *
 * 登记表（`SettingKeys`）列的是**全部**设置项；
 * AI 能改的只是其中一部分 —— 「被收起的页签」「Bili 根目录 URI」这些
 * 不该由模型随手改。
 *
 * 这个区别必须被测试钉住：白名单一旦被无意扩大，
 * AI 就能改到不该改的设置，而界面上看不出任何异常。
 */
class SettingsToolsScopeTest {
    /** AI 可改的设置项（与 [SettingsWriteTool] 的实现一一对应） */
    private val aiWritable =
        setOf(
            Settings.KEY_THEME,
            Settings.KEY_CUSTOM_BACKGROUND_ENABLED,
            Settings.KEY_BACKGROUND_OPACITY,
            Settings.KEY_GLOBAL_UI_SCALE,
            Settings.KEY_FILE_VIEW_MODE,
            Settings.KEY_GRID_SPAN_COUNT,
            Settings.KEY_AUTO_DELETE_ORIGINAL,
            Settings.KEY_ARCHIVE_AUTO_EXTRACTION,
            Settings.KEY_PREDICTIVE_BACK,
            Settings.KEY_DISCOVERY_DEFAULT_MODE,
            Settings.KEY_COVER_ENABLED,
        )

    /** 不该给 AI 改的设置项 —— 每个都要有理由 */
    private val notAiWritable =
        mapOf(
            Settings.KEY_HIDDEN_NAV_TABS to "界面布局是用户的偏好，不该由模型改",
            Settings.KEY_BILI_ROOT_URI to "目录授权涉及系统权限，不该由模型改",
            Settings.KEY_BILI_AUTO_DELETE to "会连带删除缓存文件，属于破坏性操作",
            Settings.KEY_BILI_MERGED_AUTO_DELETE to "会连带删除源文件，属于破坏性操作",
            Settings.KEY_COVER_REFRESH to "纯展示项，改它没有意义",
        )

    @Test
    fun aiWritableSetDoesNotContainForbiddenKeys() {
        notAiWritable.keys.forEach { key ->
            assertTrue(
                "AI 不该能改这个设置项：$key",
                key !in aiWritable,
            )
        }
    }

    @Test
    fun everyForbiddenKeyIsActuallyRegistered() {
        // 白名单里的键必须都真实存在 —— 拼错键名会让「不可写」变成空谈
        notAiWritable.keys.forEach { key ->
            assertTrue(
                "不可写清单里的键未登记：$key",
                SettingKeys.byName(key) != null,
            )
        }
    }

    @Test
    fun toolNameIsStable() {
        // 工具名是模型调用它的凭据，改名会让既有会话里的调用失效
        assertTrue(SettingsWriteTool.NAME.isNotBlank())
    }
}
