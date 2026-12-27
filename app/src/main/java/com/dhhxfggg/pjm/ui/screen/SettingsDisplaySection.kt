package com.dhhxfggg.pjm.ui.screen

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.AppLocale
import com.dhhxfggg.pjm.domain.util.StatusBarIconNotifier
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.navigation.NavTab
import com.dhhxfggg.pjm.ui.navigation.NavTabPolicy
import com.dhhxfggg.pjm.ui.theme.MAX_CHAT_FONT_SCALE
import com.dhhxfggg.pjm.ui.theme.MIN_CHAT_FONT_SCALE
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel

// 与「看起来是什么样」有关的三个设置页：底栏、发现页、外观。
//
// 三者改的都是同一个设置仓库里的不同键，合成一个文件是因为
// 它们共用同一套分组卡片与开关行，改样式时应当一起改。

/**
 * 底部导航设置：底栏显示哪几个页签。
 *
 * ### 为什么单独成页
 * 这段控制的是**整条底栏**，跨所有页面生效，不是任何单一页面的偏好。
 * 把它塞进「发现页」设置里会造成一个反常的结果：
 * 想收起「聊天」页的用户，得先点进「发现页」——
 * 功能存在但没人找得到，等于不存在。
 *
 * ### 关掉之后还能回来（可逆）
 * 开关是**双向**的：关掉则底栏少一项；打开则立刻回来。
 * 主页与设置页由 [NavTabPolicy.PINNED] 钉死、不可关闭 ——
 * 这一页就是「改回来」的唯一入口，把入口本身关掉会把人锁死。
 * 用户正停在被关掉的那一页时，[NavTabPolicy.fallbackRoute] 会把他送回主页，
 * 不会出现「底栏没有它、返回键也退不出去」的孤岛。
 */
@Composable
internal fun BottomTabsSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_bottom_tabs)) {
            Text(
                text = stringResource(R.string.settings_desc_bottom_tabs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            NavTab.entries
                .filter { it !in NavTabPolicy.PINNED }
                .forEach { tab ->
                    val visible = tab.id !in settings.hiddenNavTabs
                    SettingsSwitch(
                        icon = if (tab == NavTab.DISCOVERY) Lucide.Compass else Lucide.LayoutGrid,
                        title = stringResource(tab.labelRes),
                        description = stringResource(R.string.settings_desc_tab_visible),
                        checked = visible,
                        onCheckedChange = { checked ->
                            // 关掉开关即把该页签加进隐藏集合；打开即移除。
                            val next =
                                if (checked) {
                                    settings.hiddenNavTabs - tab.id
                                } else {
                                    settings.hiddenNavTabs + tab.id
                                }
                            settingsViewModel.updateSetting(Settings.KEY_HIDDEN_NAV_TABS, next)
                        },
                    )
                }
        }
        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }
}

/**
 * 发现页设置：默认分类选择（图片、视频、B站视频、音频），与其它设置项保持同一套层级。
 */
@Composable
internal fun DiscoverySettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
) {
    val options =
        listOf(
            "images" to R.string.cat_short_images,
            "videos" to R.string.cat_short_videos,
            "bili_videos" to R.string.cat_short_bili_videos,
            "audios" to R.string.cat_short_audios,
        )
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // 页签可见性不放在这一页：它控制整条底栏，入口在「使用体验 → 底部导航」。
        //
        // ### 为什么移走
        // 这段控制的是**整条底栏显示哪几项**，不是「发现页怎么用」。
        // 想收起「聊天」页的用户，第一反应是去通用/外观找，不会想到点进「发现页」——
        // 功能存在但找不到等于没有。现在它有了独立入口（见 BottomTabsSettings）。
        SettingsCategory(title = stringResource(R.string.discovery_default_cat)) {
            Text(
                text = stringResource(R.string.discovery_default_cat_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            Column(modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair)) {
                // 选项按内容宽度居中排布，不用 weight(1f) 拉满宽度，避免又宽又挤。
                options.chunked(2).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Hair),
                        horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small, Alignment.CenterHorizontally),
                    ) {
                        // 同一行两个选项宽度对半分：四个按钮大小一致，不会一宽一窄。
                        row.forEach { (value, labelRes) ->
                            PjmChip(
                                selected = settings.discoveryDefaultMode == value,
                                onClick = { settingsViewModel.updateSetting(Settings.KEY_DISCOVERY_DEFAULT_MODE, value) },
                                label = stringResource(labelRes),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        SettingsCategory(title = stringResource(R.string.discovery_random_rules)) {
            Text(
                text = stringResource(R.string.discovery_random_rules_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small),
            )
        }
        SettingsBottomSpacer()
    }
}

@Composable
internal fun AppearanceSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
    onSelectBg: () -> Unit,
) {
    val context = LocalContext.current
    val notificationPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // 用户拒绝授权时保持开关关闭，避免「开关开着却没有图标」的假象
            settingsViewModel.updateSetting(Settings.KEY_STATUS_BAR_ICON_ENABLED, granted && StatusBarIconNotifier.hasPermission(context))
        }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_interaction)) {
            SettingsSwitch(
                icon = Lucide.ArrowLeft,
                title = stringResource(R.string.settings_title_predictive_back),
                description = stringResource(R.string.settings_desc_predictive_back),
                checked = settings.predictiveBackEnabled,
                onCheckedChange = { settingsViewModel.updateSetting(Settings.KEY_PREDICTIVE_BACK, it) },
            )
        }
        // 文件库的网格列数属于「看起来是什么样」，放在外观页而不是入库/自动化规则里。
        SettingsCategory(title = stringResource(R.string.settings_cat_view_config)) {
            SettingsOptionLabel(stringResource(R.string.settings_label_grid_columns))
            Row(
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(1, 2, 3, 4, 6).forEach { count ->
                    PjmChip(
                        selected = settings.gridSpanCount == count,
                        onClick = {
                            settingsViewModel.updateSetting(Settings.KEY_GRID_SPAN_COUNT, count)
                        },
                        label = count.toString(),
                    )
                }
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_theme_colors)) {
            SettingsOptionLabel(stringResource(R.string.settings_label_theme))
            Row(
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(
                    "system" to stringResource(R.string.theme_system),
                    "light" to stringResource(R.string.theme_light),
                    "dark" to stringResource(R.string.theme_dark),
                ).forEach { (key, label) ->
                    PjmChip(
                        selected = settings.theme == key,
                        onClick = { settingsViewModel.updateSetting(Settings.KEY_THEME, key) },
                        label = label,
                    )
                }
            }
        }
        // 应用内语言：API 33+ 系统支持按应用设置 locale，低版本只跟随系统，不显示该选项。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SettingsCategory(title = stringResource(R.string.settings_cat_app_language)) {
                SettingsOptionLabel(stringResource(R.string.settings_label_app_language))
                Row(
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small).fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppLocale.options.forEach { code ->
                        val label =
                            when (code) {
                                AppLocale.SYSTEM -> stringResource(R.string.language_system)
                                AppLocale.ZH_CN -> stringResource(R.string.language_zh_cn)
                                else -> stringResource(R.string.language_en)
                            }
                        PjmChip(
                            selected = settings.appLanguage == code,
                            onClick = { settingsViewModel.updateSetting(Settings.KEY_APP_LANGUAGE, code) },
                            label = label,
                        )
                    }
                }
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_frosted_background)) {
            SettingsSwitch(
                icon = Lucide.Image,
                title =
                    stringResource(
                        R.string.settings_title_custom_bg,
                    ),
                checked = settings.isCustomBackgroundEnabled,
                onCheckedChange = {
                    settingsViewModel.updateSetting(Settings.KEY_CUSTOM_BACKGROUND_ENABLED, it)
                },
            )
            if (settings.isCustomBackgroundEnabled) {
                SettingsButton(
                    icon = Lucide.Images,
                    title = stringResource(R.string.settings_title_select_bg),
                    description = stringResource(R.string.settings_desc_select_bg),
                    onClick = onSelectBg,
                )
                SettingsStepper(
                    icon = Lucide.Contrast,
                    title =
                        stringResource(
                            R.string.settings_title_bg_opacity,
                        ),
                    value = settings.backgroundOpacity,
                    step = 0.05f,
                    onValueChange = {
                        settingsViewModel.updateSetting(Settings.KEY_BACKGROUND_OPACITY, it)
                    },
                )
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_canvas_scale)) {
            SettingsStepper(
                icon = Lucide.Maximize,
                title = stringResource(R.string.settings_title_ui_scale),
                value = settings.globalUiScale,
                valueRange =
                    0.8f..1.2f,
                step = 0.01f,
                onValueChange = { settingsViewModel.updateSetting(Settings.KEY_GLOBAL_UI_SCALE, it) },
            )
            // AI 版块的文字大小：只放大「读的东西」（回答正文、气泡、错误提示、输入框），
            // 不动卡片与图标 —— 与上面的全局缩放是两件事。
            SettingsStepper(
                icon = Lucide.Type,
                title = stringResource(R.string.settings_title_ai_font_scale),
                value = settings.aiFontScale,
                valueRange = MIN_CHAT_FONT_SCALE..MAX_CHAT_FONT_SCALE,
                step = 0.05f,
                onValueChange = { settingsViewModel.updateSetting(Settings.KEY_AI_FONT_SCALE, it) },
            )
        }
        // 「库封面」：首页分类卡片上使用的随机封面图。
        SettingsCategory(title = stringResource(R.string.settings_cat_cabinet_cover)) {
            SettingsSwitch(
                icon = Lucide.Image,
                title = stringResource(R.string.settings_title_random_cover),
                description = stringResource(R.string.settings_desc_random_cover),
                checked = settings.coverEnabled,
                onCheckedChange = { settingsViewModel.updateSetting(Settings.KEY_COVER_ENABLED, it) },
            )
            if (settings.coverEnabled) {
                SettingsOptionLabel(stringResource(R.string.settings_label_cover_refresh))
                Row(
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                ) {
                    listOf("daily" to R.string.cover_refresh_daily, "each" to R.string.cover_refresh_each).forEach { (key, labelRes) ->
                        PjmChip(
                            selected = settings.coverRefresh == key,
                            onClick = { settingsViewModel.updateSetting(Settings.KEY_COVER_REFRESH, key) },
                            label = stringResource(labelRes),
                        )
                    }
                }
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_title_status_bar_icon)) {
            SettingsSwitch(
                icon = Lucide.PanelTop,
                title = stringResource(R.string.settings_title_status_bar_icon),
                description = stringResource(R.string.settings_desc_status_bar_icon),
                checked = settings.statusBarIconEnabled,
                onCheckedChange = { checked ->
                    if (!checked) {
                        settingsViewModel.updateSetting(Settings.KEY_STATUS_BAR_ICON_ENABLED, false)
                    } else if (StatusBarIconNotifier.hasPermission(context)) {
                        settingsViewModel.updateSetting(Settings.KEY_STATUS_BAR_ICON_ENABLED, true)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        // 按需申请：只有用户主动点开这个开关时才弹系统通知授权框
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        settingsViewModel.updateSetting(Settings.KEY_STATUS_BAR_ICON_ENABLED, false)
                    }
                },
            )
        }
        SettingsBottomSpacer()
    }
}
