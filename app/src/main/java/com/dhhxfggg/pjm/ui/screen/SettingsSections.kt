package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.PresetSage
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel

// 设置首页的分类列表。
//
// 每个条目只负责「跳到哪个二级页」和「当前配置摘要」两件事：
// 摘要让用户不进页面也能判断「到底配没配」，避免逐页点开确认。
// 二级页本体分散在同目录的 Settings*Section 文件里。

@Composable
internal fun MainCategoryList(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
    managedAppCount: Int,
    /** AI 配置摘要（未配置时为 null）；由调用方读实际配置传进来 */
    aiSummary: String? = null,
    onNavigate: (SettingsPage) -> Unit,
    // 备份已安装应用走独立路由（自己带搜索框和整屏列表），所以是回调而不是二级页面
    onOpenAppBackup: () -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // ============================================================
        // 分组按「用户什么时候会来找它」排，不按代码模块切
        //
        // 按代码模块划分会跟着代码走而不跟着用途走，于是出现三种错位：
        //   · 发现页（决定发现页怎么浏览）会被放进「内容与导入」，跟
        //     「文件怎么入库」混在一起；
        //   · 应用接管、传输、外观会被挤在同一组「通用」里，彼此没有共同点；
        //   · 维护页里有十几项（更新、查重、完整性校验、清缓存、清日志、
        //     导出日志、恢复出厂设置……），首页却只有一行、说明还只写了其中
        //     一半 —— 用户看不出这一页能解决的是不是自己的问题。
        //
        // 所以按使用频率与心智重排，从上到下就是「日常 → 偶尔 → 出问题」：
        //  1. 【AI 助手】日常最常来的配置中心：模型服务、人格、授权范围、
        //     对话记录都在这一块。模型服务在这里给出直接入口（它仍是
        //     自己的二级页面），但首页不重复摆开关 —— 开关的唯一所有者还是
        //     AI 页，首页只负责「找得到」。
        //  2. 【外观与导航】应用长什么样：主题、背景、底栏。
        //  3. 【声音与播放】音频输出与均衡器。
        //  4. 【浏览与发现】发现页默认怎么看、随机规则。
        //  5. 【内容与导入】只管「文件」本身：怎么进库。
        //  6. 【传输与分享】文件怎么出库、怎么发给别的设备。
        //  7. 【接管与系统】要跨到别的应用、要系统权限才成立的开关。
        //     单独成组：它一旦打开就要常驻后台，代价与前三组不一样，
        //     不该混进「改个显示效果」那一列。
        //  8. 【诊断与维护】出问题才来。维护页里那十几项不在这里展开
        //     （展开会让首页爆炸），只把入口说明写全，让人一眼看出里面有
        //     更新、校验、清理和重置。
        // ============================================================

        // ---- 1. AI 助手（日常，最重要）----
        SettingsCategory(title = stringResource(R.string.settings_group_ai)) {
            SettingsButton(
                icon = Lucide.Bot,
                title = stringResource(R.string.settings_title_ai),
                description =
                    aiSummary?.let {
                        // 配好了就显示「哪个服务 · 哪个模型」：
                        // 只写「AI 助手」的话，用户点进去之前不知道现在用的是谁。
                        stringResource(R.string.settings_desc_ai_configured, it)
                    } ?: stringResource(R.string.settings_desc_ai_not_configured),
                onClick = { onNavigate(SettingsPage.Ai) },
                accent = PresetLavender,
            )
            // 模型服务/人格/授权范围都在「AI 助手」页里，首页不再单独摆入口 ——
            // 同一个功能对外有两个入口，用户不知道该点哪个，也容易以为那是两处不同的设置。
            Text(
                text = stringResource(R.string.settings_desc_ai_hub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
        }

        // ---- 2. 外观与导航（应用长什么样）----
        SettingsCategory(title = stringResource(R.string.settings_group_appearance)) {
            SettingsButton(
                icon = Lucide.Palette,
                title = stringResource(R.string.settings_title_appearance),
                description =
                    stringResource(
                        R.string.settings_desc_appearance_summary,
                        settings.theme,
                        "%.2f".format(settings.globalUiScale),
                    ),
                onClick = { onNavigate(SettingsPage.Appearance) },
                accent = PresetLavender,
            )
            // 底部导航改的是整条底栏的外观与可达性，和外观同层：
            // 都是「应用长什么样、怎么操作」，不涉及任何文件。
            SettingsButton(
                icon = Lucide.LayoutGrid,
                title = stringResource(R.string.settings_title_bottom_tabs),
                description = stringResource(R.string.settings_desc_bottom_tabs_summary),
                onClick = { onNavigate(SettingsPage.BottomTabs) },
                accent = PresetDustyBlue,
            )
        }

        // ---- 3. 声音与播放 ----
        SettingsCategory(title = stringResource(R.string.settings_group_audio)) {
            SettingsButton(
                icon = Lucide.Speaker,
                title = stringResource(R.string.settings_title_audio_playback),
                description = stringResource(R.string.settings_desc_audio_playback),
                onClick = { onNavigate(SettingsPage.Audio) },
                accent = PresetRose,
            )
        }

        // ---- 4. 浏览与发现 ----
        // 发现页管的是「发现页默认怎么看」，单独成组：
        // 放在「内容与导入」会让人先猜「浏览偏好」被归到文件里，找不到入口。
        SettingsCategory(title = stringResource(R.string.settings_group_browse)) {
            SettingsButton(
                icon = Lucide.Compass,
                title = stringResource(R.string.settings_title_discovery),
                description = stringResource(R.string.settings_desc_discovery),
                onClick = { onNavigate(SettingsPage.Discovery) },
                accent = PresetLavender,
            )
        }

        // ---- 5. 内容与导入（文件怎么进库）----
        SettingsCategory(title = stringResource(R.string.settings_group_content)) {
            SettingsButton(
                icon = Lucide.Database,
                title = stringResource(R.string.settings_title_auto_ingest),
                description =
                    stringResource(
                        R.string.settings_desc_auto_delete_summary,
                        if (settings.autoDeleteOriginal) stringResource(R.string.toggle_on) else stringResource(R.string.toggle_off),
                    ),
                onClick = { onNavigate(SettingsPage.Ingestion) },
                accent = PresetForest,
            )
            SettingsButton(
                icon = Lucide.MonitorPlay,
                title = stringResource(R.string.settings_title_bili_scan_strategy),
                description =
                    stringResource(
                        R.string.settings_desc_bili_auto_delete_summary,
                        if (settings.biliAutoDelete) stringResource(R.string.toggle_on) else stringResource(R.string.toggle_off),
                    ),
                onClick = { onNavigate(SettingsPage.Bilibili) },
                accent = PresetBiliPink,
            )
            // 备份已安装应用：产物落在「其他」分类，与「文件怎么进库」同组最直观。
            SettingsButton(
                icon = Lucide.Package,
                title = stringResource(R.string.app_backup_settings_title),
                description = stringResource(R.string.app_backup_settings_desc),
                onClick = onOpenAppBackup,
                accent = PresetSage,
            )
            SettingsButton(
                icon = com.composables.icons.lucide.Lucide.ShieldCheck,
                title = stringResource(R.string.pjm_backup_entry_title),
                description = stringResource(R.string.pjm_backup_entry_desc),
                onClick = { onNavigate(SettingsPage.FullBackup) },
                accent = PresetForest,
            )
        }

        // ---- 6. 传输与分享（文件怎么出库）----
        // 与「内容与导入」方向相反：那一组把文件收进来，这一组把文件送出去。
        // 拆成两组后，用户不必在「入库规则」里找「传到电脑」。
        SettingsCategory(title = stringResource(R.string.settings_group_transfer)) {
            SettingsButton(
                icon = Lucide.MonitorSmartphone,
                title = stringResource(R.string.settings_title_transfer),
                description = stringResource(R.string.settings_desc_transfer),
                onClick = { onNavigate(SettingsPage.Transfer) },
                accent = PresetForest,
            )
        }

        // ---- 7. 接管与系统（跨应用、要系统权限）----
        // 单独成组而不是并进「内容与导入」：它改的不是入库规则，
        // 而是「允不允许本应用去别的应用的地盘取文件」，还要后台常驻权限。
        // 打开它是有代价的决定，所以给它自己一块，而不是混在文件列表里。
        SettingsCategory(title = stringResource(R.string.settings_group_system)) {
            SettingsButton(
                icon = Lucide.ShieldCheck,
                title = stringResource(R.string.file_perm_entry_title),
                description = stringResource(R.string.file_perm_entry_desc),
                onClick = { onNavigate(SettingsPage.FileAccessPermissions) },
                accent = PresetForest,
            )
            SettingsButton(
                icon = Lucide.Smartphone,
                title = stringResource(R.string.settings_title_app_takeover),
                description =
                    if (managedAppCount > 0) {
                        stringResource(R.string.settings_desc_app_takeover_summary, managedAppCount)
                    } else {
                        stringResource(R.string.settings_desc_app_takeover_off)
                    },
                onClick = { onNavigate(SettingsPage.AppsTakeover) },
                accent = PresetDustyBlue,
            )
        }

        // ---- 8. 诊断与维护（出问题才来）----
        SettingsCategory(title = stringResource(R.string.settings_group_data)) {
            SettingsButton(
                icon = Lucide.Wrench,
                title = stringResource(R.string.settings_title_diag_maintenance),
                // 说明必须把「里面有什么」写全：这一页是排障时唯一的去处，
                // 只写「诊断与维护」的话，用户不知道自己遇到的问题归不归它管。
                description = stringResource(R.string.settings_desc_maintenance_contents),
                onClick = { onNavigate(SettingsPage.Maintenance) },
                accent = PresetAmber,
            )
        }
        // 列表铺到屏幕底部（底栏透明），末尾补出底栏高度：
        // 保证最后一项能完整滚出来并点得到
        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }
}
