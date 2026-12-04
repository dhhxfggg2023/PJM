package com.dhhxfggg.pjm.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.shizuku.EmbeddedPrivilegedIo
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.navigation.NavTab
import com.dhhxfggg.pjm.ui.navigation.NavTabPolicy
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.PresetSage
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 递归求目录总大小，用于诊断页显示缓存与日志占用。
 *
 * @return 累计字节数，目录不可读时为 0
 */
private fun dirSizeBytes(dir: File?): Long = dir?.listFiles()?.sumOf { if (it.isFile) it.length() else dirSizeBytes(it) } ?: 0L

/**
 * 均衡器面板：5 根纵向推子。
 * 独立成面板而不是塞进设置列表，是为了让推子独享手势，拖动时不会被页面滚动抢走。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqualizerPanel(
    gains: MutableList<Float>,
    onDismiss: () -> Unit,
    onCommit: (Int, Float) -> Unit,
    onReset: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.eq_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                // 一键把 5 段推子归零（±0 dB），省去一段段拖回去
                TextButton(onClick = onReset) { Text(stringResource(R.string.eq_reset)) }
            }
            // 推子长度跟随可用空间：竖向推子太短就没法微调，因此保底 200dp
            BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                // 面板整体占屏约 0.6，推子只占其中一段：太高反而不方便拇指够到顶
                val travel = (maxHeight * 0.45f).coerceIn(200.dp, 300.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AudioSettings.BAND_FREQS.indices.forEach { index ->
                        // 每段等分列宽；推子自己 fillMaxWidth 撑满列宽。
                        // 不用「横向度量 + rotate(-90°)」摆成竖向：旋转只改绘制，布局尺寸与点击命中区
                        // 仍留在横向上，窄容器里还得靠 requiredWidth 绕开父约束，结果是轨道画得比容器长、
                        // 手指按下去命中的却是别的位置。直接给一根竖向推子，三者才能一致。
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = (if (gains[index] >= 0f) "+" else "") + gains[index].toInt().toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            PjmSlider(
                                value = gains[index],
                                valueRange = -12f..12f,
                                onValueChange = { gains[index] = it },
                                onValueChangeFinished = { onCommit(index, gains[index]) },
                                vertical = true,
                                // 高度由布局给（travel），宽度填满本列 —— 真正的纵向推子，
                                // 拖动方向、轨道长度、命中区三者一致
                                modifier = Modifier.fillMaxWidth().height(travel),
                            )
                            Text(
                                text = AudioSettings.BAND_LABELS[index],
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.eq_band_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
internal fun MainCategoryList(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
    managedAppCount: Int,
    onNavigate: (SettingsPage) -> Unit,
    // 备份已安装应用走独立路由（自己带搜索框和整屏列表），所以是回调而不是二级页面
    onOpenAppBackup: () -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // 「通用」：日常最常改的两项（外观 + 接管），按常规层级习惯放在最上面
        SettingsCategory(title = stringResource(R.string.settings_group_general)) {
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
            SettingsButton(
                icon = Lucide.Speaker,
                title = stringResource(R.string.settings_title_audio_playback),
                description = stringResource(R.string.settings_desc_audio_playback),
                onClick = { onNavigate(SettingsPage.Audio) },
                accent = PresetRose,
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
            SettingsButton(
                icon = Lucide.MonitorSmartphone,
                title = stringResource(R.string.settings_title_transfer),
                description = stringResource(R.string.settings_desc_transfer),
                onClick = { onNavigate(SettingsPage.Transfer) },
                accent = PresetForest,
            )
        }
        // 「内容与导入」：决定文件怎么进库
        SettingsCategory(title = stringResource(R.string.settings_group_content)) {
            SettingsButton(
                icon = Lucide.Database,
                title = stringResource(R.string.settings_title_auto_ingest),
                description =
                    stringResource(
                        R.string.settings_desc_auto_delete_grid,
                        if (settings.autoDeleteOriginal) stringResource(R.string.toggle_on) else stringResource(R.string.toggle_off),
                        settings.gridSpanCount,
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
            SettingsButton(
                icon = Lucide.Play,
                title = stringResource(R.string.settings_title_discovery),
                description = stringResource(R.string.settings_desc_discovery),
                onClick = { onNavigate(SettingsPage.Discovery) },
                accent = PresetLavender,
            )
            // 备份已安装应用：产物落在「其他」分类，与「文件怎么进库」同组最容易找到
            SettingsButton(
                icon = Lucide.Package,
                title = stringResource(R.string.app_backup_settings_title),
                description = stringResource(R.string.app_backup_settings_desc),
                onClick = onOpenAppBackup,
                accent = PresetSage,
            )
        }
        // 「数据与维护」：诊断、清理、校验
        SettingsCategory(title = stringResource(R.string.settings_group_data)) {
            SettingsButton(
                icon = Lucide.Wrench,
                title = stringResource(R.string.settings_title_diag_maintenance),
                description = stringResource(R.string.settings_desc_diag_maintenance),
                onClick = { onNavigate(SettingsPage.Maintenance) },
                accent = PresetAmber,
            )
        }
        // 列表铺到屏幕底部（底栏透明），末尾补出底栏高度，
        // 保证「系统诊断与维护」这类最后一项能完整滚出来并点到
        Spacer(Modifier.height(24.dp))
        SettingsBottomSpacer()
    }
}

/**
 * 音频播放设置：5 段均衡器与应用内音量。
 * 两者都全局生效，后台播放同样走这套配置。
 */
@Composable
internal fun AudioPlaybackSettings() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(AudioSettings.isEqualizerEnabled(context)) }
    var volume by remember { mutableFloatStateOf(AudioSettings.appVolume(context)) }
    val gains =
        remember {
            mutableStateListOf<Float>().apply {
                AudioSettings.BAND_FREQS.indices.forEach { add(AudioSettings.bandGainDb(context, it)) }
            }
        }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_audio)) {
            SettingsSwitch(
                icon = Lucide.SlidersHorizontal,
                title = stringResource(R.string.audio_eq_enabled),
                description = stringResource(R.string.audio_eq_hint),
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    AudioSettings.setEqualizerEnabled(context, it)
                },
                accent = PresetLavender,
            )
            // 均衡器放在独立面板里用纵向推子：列表里的横向滑块在滚动时很容易被误触，
            // 面板内没有滚动，各推子互不干扰。
            var showEqPanel by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        AudioSettings.BAND_LABELS.indices.joinToString("  ") { index ->
                            AudioSettings.BAND_LABELS[index] + " " + gains[index].toInt().toString()
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { showEqPanel = true }) { Text(stringResource(R.string.eq_adjust)) }
            }
            if (showEqPanel) {
                EqualizerPanel(
                    gains = gains,
                    onDismiss = { showEqPanel = false },
                    onCommit = { index, value -> AudioSettings.setBandGainDb(context, index, value) },
                    onReset = {
                        for (index in gains.indices) {
                            gains[index] = 0f
                            AudioSettings.setBandGainDb(context, index, 0f)
                        }
                    },
                )
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_volume)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text(
                    text = stringResource(R.string.audio_app_volume) + "  " + (volume * 100).toInt() + "%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PjmSlider(
                    value = volume,
                    valueRange = 0f..1f,
                    onValueChange = { volume = it },
                    onValueChangeFinished = { AudioSettings.setAppVolume(context, volume) },
                )
            }
        }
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
        // 页签可见性放在「发现页」设置里：用户想收起哪一页，第一反应是来这里找。
        // 隐藏集合存的是「不要显示什么」，主页由 NavTabPolicy 钉死永远可见。
        SettingsCategory(title = stringResource(R.string.settings_cat_bottom_tabs)) {
            Text(
                text = stringResource(R.string.settings_desc_bottom_tabs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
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
                            // 关掉开关 = 把该页签加进隐藏集合；打开 = 移除。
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
        SettingsCategory(title = stringResource(R.string.discovery_default_cat)) {
            Text(
                text = stringResource(R.string.discovery_default_cat_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                // 选项按内容宽度居中排布，不用 weight(1f) 拉满宽度，避免又宽又扁
                options.chunked(2).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        // 同一行两个选项宽度对半分：四个按钮大小一致，不会一个宽一个窄
                        row.forEach { (value, labelRes) ->
                            FilterChip(
                                selected = settings.discoveryDefaultMode == value,
                                onClick = { settingsViewModel.updateSetting(Settings.KEY_DISCOVERY_DEFAULT_MODE, value) },
                                label = { Text(stringResource(labelRes)) },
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
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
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
        SettingsCategory(title = stringResource(R.string.settings_cat_theme_colors)) {
            SettingsOptionLabel(stringResource(R.string.settings_label_theme))
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(
                    "system" to stringResource(R.string.theme_system),
                    "light" to stringResource(R.string.theme_light),
                    "dark" to stringResource(R.string.theme_dark),
                ).forEach { (key, label) ->
                    FilterChip(selected = settings.theme == key, onClick = {
                        settingsViewModel.updateSetting(Settings.KEY_THEME, key)
                    }, label = { Text(label) })
                }
            }
            // Android 12+ 壁纸动态取色开关：关闭后使用内置海洋蓝莫兰迪配色
            SettingsSwitch(
                icon = Lucide.Palette,
                title = stringResource(R.string.settings_title_dynamic_color),
                description = stringResource(R.string.settings_desc_dynamic_color),
                checked = settings.isDynamicColorEnabled,
                onCheckedChange = { settingsViewModel.updateSetting(Settings.KEY_DYNAMIC_COLOR, it) },
            )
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
        }
        // 「库封面」：首页分类卡片上使用的随机封面图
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
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("daily" to R.string.cover_refresh_daily, "each" to R.string.cover_refresh_each).forEach { (key, labelRes) ->
                        FilterChip(
                            selected = settings.coverRefresh == key,
                            onClick = { settingsViewModel.updateSetting(Settings.KEY_COVER_REFRESH, key) },
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
            }
        }
        SettingsBottomSpacer()
    }
}

@Composable
internal fun IngestionSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_view_config)) {
            SettingsOptionLabel(stringResource(R.string.settings_label_grid_columns))
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(1, 2, 3, 4, 6).forEach { count ->
                    FilterChip(selected = settings.gridSpanCount == count, onClick = {
                        settingsViewModel.updateSetting(Settings.KEY_GRID_SPAN_COUNT, count)
                    }, label = { Text(count.toString()) })
                }
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_auto_rules)) {
            SettingsSwitch(
                icon = Lucide.Trash2,
                title =
                    stringResource(
                        R.string.setting_auto_delete_original,
                    ),
                description =
                    stringResource(
                        R.string.setting_auto_delete_original_desc,
                    ),
                checked = settings.autoDeleteOriginal,
                onCheckedChange = {
                    settingsViewModel.updateSetting(Settings.KEY_AUTO_DELETE_ORIGINAL, it)
                },
            )
            SettingsSwitch(
                icon = Lucide.FileUp,
                title =
                    stringResource(
                        R.string.settings_title_auto_extract,
                    ),
                description =
                    stringResource(
                        R.string.settings_desc_auto_extract,
                    ),
                checked = settings.isArchiveAutoExtractionEnabled,
                onCheckedChange = {
                    settingsViewModel.updateSetting(Settings.KEY_ARCHIVE_AUTO_EXTRACTION, it)
                },
            )

            // 密码记忆：开关状态存在 SharedPreferences（与密码本体同一个存储），
            // 用本地状态刷新，因为它不参与 Settings 数据流的整体序列化。
            val composeContext = LocalContext.current
            var rememberPassword by remember { mutableStateOf(ArchivePasswordStore.isEnabled(composeContext)) }
            var savedCount by remember { mutableStateOf(ArchivePasswordStore.size(composeContext)) }
            SettingsSwitch(
                icon = Lucide.KeyRound,
                title = stringResource(R.string.settings_remember_archive_password),
                description =
                    if (rememberPassword) {
                        stringResource(R.string.settings_saved_password_count, savedCount)
                    } else {
                        stringResource(R.string.settings_remember_archive_password_desc)
                    },
                checked = rememberPassword,
                onCheckedChange = { enabled ->
                    rememberPassword = enabled
                    ArchivePasswordStore.setEnabled(composeContext, enabled)
                    savedCount = ArchivePasswordStore.size(composeContext)
                },
            )
            var showPasswordList by remember { mutableStateOf(false) }
            var showClearConfirm by remember { mutableStateOf(false) }
            // 文案在组合期取好：stringResource 只能在 @Composable 上下文调用，
            // 放进 onClick 这类普通 lambda 里编译期就会报错。
            val clearedMsg = stringResource(R.string.toast_saved_password_cleared)
            if (rememberPassword && savedCount > 0) {
                Row(modifier = Modifier.padding(start = 12.dp)) {
                    TextButton(onClick = { showPasswordList = true }) {
                        Text(stringResource(R.string.settings_view_saved_password))
                    }
                    TextButton(
                        onClick = {
                            // 清除不可撤销：必须先弹确认，不能一点就抹掉全库密码
                            showClearConfirm = true
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.settings_clear_saved_password),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            if (showClearConfirm) {
                PjmAeroDialog(
                    onDismissRequest = { showClearConfirm = false },
                    title = stringResource(R.string.dialog_title_clear_saved_password),
                    icon = { Icon(Lucide.Trash2, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                ArchivePasswordStore.clear(composeContext)
                                savedCount = 0
                                showClearConfirm = false
                                AppNoticeBus.success(title = clearedMsg)
                            },
                        ) {
                            Text(
                                text = stringResource(R.string.action_delete),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showClearConfirm = false }) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    },
                ) {
                    Text(
                        text = stringResource(R.string.dialog_msg_clear_saved_password, savedCount),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (showPasswordList) {
                SavedPasswordsDialog(
                    entries = ArchivePasswordStore.savedEntries(composeContext),
                    onDismiss = { showPasswordList = false },
                )
            }
        }
        SettingsBottomSpacer()
    }
}

/**
 * 已保存的解压密码列表。
 *
 * 只读展示：密码明文可见（本机密钥库解密后才会到这里），但没有任何修改入口 ——
 * 改密码没有意义（下次自动尝试的仍是压缩包真正的那一个），要调整只能清除后重新积累。
 */
@Composable
private fun SavedPasswordsDialog(
    entries: List<ArchivePasswordStore.SavedEntry>,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_saved_passwords),
        icon = { Icon(Lucide.KeyRound, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_confirm))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
        ) {
            Text(
                text =
                    if (entries.isEmpty()) {
                        stringResource(R.string.dialog_msg_saved_passwords_empty)
                    } else {
                        stringResource(R.string.dialog_msg_saved_passwords)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            entries.forEach { entry ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(
                        // 等宽字体：密码常含易混字符（l/1、O/0），比例字体下对不齐也看不清
                        text = entry.password,
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            if (entry.usedAt > 0L) {
                                stringResource(
                                    R.string.dialog_saved_password_used_at,
                                    FileUtils.formatFileTime(entry.usedAt),
                                )
                            } else {
                                stringResource(R.string.dialog_saved_password_never_used)
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BilibiliSettings(
    settings: Settings.AppSettings,
    settingsViewModel: SettingsViewModel,
    onOpenPicker: () -> Unit,
    onOpenMergedPicker: () -> Unit,
) {
    val context = LocalContext.current
    var showPrivilegedAdbDialog by remember { mutableStateOf(false) }
    // 销毁 SAF 授权的二次确认（不可逆操作必须有确认，见 #223）
    var showClearAuthConfirm by remember { mutableStateOf(false) }
    // 文案在组合期取好：LocalContext.getString 读出的资源不会跟随语言与配置变化
    // （lint 的 LocalContextResources），下面的回调直接复用这些值。
    val privilegedReadyMsg = stringResource(R.string.toast_privileged_ready_all)
    val privilegedNotRunningMsg = stringResource(R.string.toast_privileged_not_running)
    val authRecordsDestroyedMsg = stringResource(R.string.toast_auth_records_destroyed)
    val copiedMsg = stringResource(R.string.toast_copied_to_clipboard)

    // 检测 PJM 内置特权服务（shell 身份）是否在线。
    // 轮询只在页面可见（STARTED）时进行：while(true) 在离屏后仍会每 3 秒 ping 一次特权进程
    // 且没有停止路径，改用 repeatOnLifecycle 后，退到后台即停止。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var privilegedReady by remember { mutableStateOf(false) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                privilegedReady = EmbeddedPrivilegedIo.isAvailable(context)
                delay(3000)
            }
        }
    }
    // 状态变化时用横幅提示（就绪/未运行），不做成按钮
    var lastPrivilegedReady by remember { mutableStateOf(false) }
    LaunchedEffect(privilegedReady) {
        if (privilegedReady != lastPrivilegedReady) {
            lastPrivilegedReady = privilegedReady
            val msg = if (privilegedReady) privilegedReadyMsg else privilegedNotRunningMsg
            AppNoticeBus.info(title = msg)
        }
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_privileged_access)) {
            // 状态卡（非按钮，仅展示）+ 横幅提示
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors =
                    CardDefaults.cardColors(
                        containerColor =
                            if (privilegedReady) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                    ),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Lucide.ShieldCheck,
                        null,
                        tint = if (privilegedReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            if (privilegedReady) {
                                stringResource(R.string.settings_status_privileged_ready)
                            } else {
                                stringResource(R.string.settings_status_privileged_not_running)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (privilegedReady) {
                                stringResource(R.string.settings_desc_privileged_ready_detail)
                            } else {
                                stringResource(R.string.settings_desc_privileged_not_running_detail)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // 电脑 adb 启动命令（带设备序列号，避免开着模拟器时发错设备）
            SettingsButton(
                icon = Lucide.Terminal,
                title = stringResource(R.string.settings_title_adb_start_service),
                description = stringResource(R.string.settings_desc_adb_start_service),
                onClick = {
                    EmbeddedPrivilegedIo.prepareStartScript(context)
                    showPrivilegedAdbDialog = true
                },
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_data_access)) {
            // 导入未合并视频（选择目录，识别并合并 B站 分离的 m4s 音视频）
            SettingsButton(
                icon = Lucide.FolderDown,
                title = stringResource(R.string.settings_title_import_unmerged),
                description = stringResource(R.string.settings_desc_import_unmerged),
                onClick = onOpenPicker,
            )
            SettingsButton(
                icon = Lucide.Clapperboard,
                title = stringResource(R.string.settings_title_bili_merged_import),
                description = stringResource(R.string.settings_desc_bili_merged_import),
                onClick = onOpenMergedPicker,
            )
            // 销毁授权是**不可逆**操作：旧实现挂在「导入未合并」这一行的长按上，
            // 没有二次确认、也没有任何提示，长按误触就会丢掉全部 SAF 授权（#223）。
            // 现在改成独立按钮 + 明确确认框。
            SettingsButton(
                icon = Lucide.Eraser,
                title = stringResource(R.string.settings_title_clear_bili_auth),
                description = stringResource(R.string.settings_desc_clear_bili_auth),
                onClick = { showClearAuthConfirm = true },
                accent = PresetRose,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_post_process)) {
            // 未合并与已合并视频共用一个自动删除开关，导入后统一删除源文件
            SettingsSwitch(
                icon = Lucide.Eraser,
                title = stringResource(R.string.settings_title_bili_auto_delete),
                description = stringResource(R.string.settings_desc_bili_auto_delete),
                checked = settings.biliAutoDelete,
                onCheckedChange = { checked ->
                    // 两个存储键同步写入，保证未合并与已合并两条导入路径行为一致
                    settingsViewModel.updateSetting(Settings.KEY_BILI_AUTO_DELETE, checked)
                    settingsViewModel.updateSetting(Settings.KEY_BILI_MERGED_AUTO_DELETE, checked)
                },
            )
        }
        SettingsBottomSpacer()
    }

    // 电脑 adb 启动内置特权服务的命令对话框（命令带设备序列号，避免多设备时发错目标）

    if (showClearAuthConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showClearAuthConfirm = false },
            title = stringResource(R.string.dialog_title_clear_bili_auth),
            icon = { Icon(Lucide.Eraser, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            confirmButton = {
                Button(
                    onClick = {
                        showClearAuthConfirm = false
                        // 真正销毁：释放全部持久化授权并清掉 B 站根目录设置
                        context.contentResolver.persistedUriPermissions.forEach {
                            try {
                                context.contentResolver.releasePersistableUriPermission(
                                    it.uri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                )
                            } catch (_: Exception) {
                            }
                        }
                        settingsViewModel.updateSetting(Settings.KEY_BILI_ROOT_URI, null)
                        AppNoticeBus.success(title = authRecordsDestroyedMsg)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.action_confirm_delete)) }
            },
            dismissButton = { TextButton(onClick = { showClearAuthConfirm = false }) { Text(stringResource(R.string.action_cancel)) } },
        ) {
            Text(stringResource(R.string.dialog_msg_clear_bili_auth), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (showPrivilegedAdbDialog) {
        // 先弹窗、再算命令：取设备序列号要走系统调用，不能拖慢弹窗第一帧
        // 空串有两种完全不同的原因：外部存储不可用 vs. 运行在工作资料/其他用户下。
        // 一起算出来，UI 才能给出正确指引（后者只能改用 Shizuku）。
        val adbState by produceState(initialValue = "" to false) {
            value =
                withContext(Dispatchers.IO) {
                    val command = EmbeddedPrivilegedIo.getStartCommand(context)
                    command to !EmbeddedPrivilegedIo.isPrimaryUser(context)
                }
        }
        val adbCommand = adbState.first
        val adbCommandSecondaryUser = adbState.second
        PjmAeroDialog(
            onDismissRequest = { showPrivilegedAdbDialog = false },
            title = stringResource(R.string.settings_title_adb_start_service_dialog),
            confirmButton = {
                Button(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("pjm_start", adbCommand))
                        showPrivilegedAdbDialog = false
                        AppNoticeBus.info(title = copiedMsg)
                    },
                    enabled = adbCommand.isNotEmpty(),
                ) { Text(stringResource(R.string.action_copy_command)) }
            },
            dismissButton = { TextButton(onClick = { showPrivilegedAdbDialog = false }) { Text(stringResource(R.string.action_cancel)) } },
        ) {
            Column {
                Text(stringResource(R.string.dialog_label_steps), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.dialog_msg_adb_steps), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(
                                MaterialTheme.shapes.medium,
                            ).background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp),
                ) {
                    if (adbCommand.isEmpty()) {
                        // getStartCommand 返回空串：直接显示空白框会让用户以为「命令还没加载完」
                        // 而一直等，必须明确说明失败原因，并区分两种成因。
                        Text(
                            stringResource(
                                if (adbCommandSecondaryUser) {
                                    R.string.dialog_msg_adb_command_secondary_user
                                } else {
                                    R.string.dialog_msg_adb_command_unavailable
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Text(adbCommand, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.dialog_msg_adb_multi_device_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun MaintenanceSettings(
    settingsViewModel: SettingsViewModel,
    onCheckUpdate: () -> Unit,
    onCheckIntegrity: () -> Unit,
    onExportLogs: () -> Unit,
    onClearCache: () -> Unit,
    onClearLogs: () -> Unit,
    onFactoryReset: () -> Unit,
    onRandomShare: () -> Unit,
    refreshToken: Int = 0,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_asset_maintenance)) {
            SettingsButton(
                icon = Lucide.SquareCheck,
                title =
                    stringResource(
                        R.string.settings_title_clean_duplicates,
                    ),
                description = stringResource(R.string.settings_desc_clean_duplicates),
                onClick = {
                    settingsViewModel.scanForDuplicates()
                },
            )
            SettingsButton(
                icon = Lucide.ShieldCheck,
                title = stringResource(R.string.settings_title_integrity_check),
                description = stringResource(R.string.settings_desc_integrity_check),
                onClick = onCheckIntegrity,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_update)) {
            SettingsButton(
                icon = Lucide.Download,
                title = stringResource(R.string.settings_title_check_update),
                description = stringResource(R.string.settings_desc_check_update),
                onClick = onCheckUpdate,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_random_share)) {
            SettingsButton(
                icon = Lucide.Shuffle,
                title = stringResource(R.string.settings_title_random_share),
                description = stringResource(R.string.settings_desc_random_share),
                onClick = onRandomShare,
            )
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_diagnostics)) {
            val ctx = LocalContext.current
            // 显示各自当前占用：缓存 = 临时文件 + 阅读器分页缓存；日志 = files/logs。
            // 只统计「点一下能被清掉」的部分；缩略图（filesDir/thumbnails、filesDir/pjm_thumbnail_cache）
            // 不在其列，也不会被「清除缓存」删除 —— 它们由 ThumbnailCache 跟随源文件，
            // 源文件删掉时同步删除，不需要用户手动清理。
            // 统计只在 refreshToken 变化时算一次：每 2 秒递归遍历 cacheDir 与 logs 并重组，
            // 只要设置页在屏上就会持续抢占 IO。
            val cacheBytes by
                produceState(0L, refreshToken) {
                    value = withContext(Dispatchers.IO) { dirSizeBytes(ctx.cacheDir) }
                }
            val logBytes by
                produceState(0L, refreshToken) {
                    value = withContext(Dispatchers.IO) { dirSizeBytes(File(ctx.filesDir, "logs")) }
                }
            // 清除缓存与清除日志是两个独立入口，互不牵连
            SettingsButton(
                icon = Lucide.Brush,
                title = stringResource(R.string.settings_title_clear_cache_all),
                description = stringResource(R.string.settings_size_now, stringResource(R.string.settings_desc_clear_cache_only_tmp), FileUtils.formatFileSize(cacheBytes)),
                onClick = onClearCache,
            )
            SettingsButton(
                icon = Lucide.FileX,
                title = stringResource(R.string.settings_title_clear_logs),
                description = stringResource(R.string.settings_size_now, stringResource(R.string.settings_desc_clear_logs), FileUtils.formatFileSize(logBytes)),
                onClick = onClearLogs,
            )
            SettingsButton(icon = Lucide.Bug, title = stringResource(R.string.settings_title_export_logs), onClick = onExportLogs)
            SettingsButton(icon = Lucide.RotateCcw, title = stringResource(R.string.settings_title_factory_reset), onClick = onFactoryReset)
        }
        SettingsBottomSpacer()
    }
}
