package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.debug.DebugSeedEntry
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

// 维护设置页：缓存与日志占用、完整性检查、检查更新、恢复出厂。
//
// 占用统计与清理都在 IO 线程完成，界面只读结果；
// 清理后通过 refreshToken 让本页重新统计，用户不必退出再进来。

/**
 * 递归求目录总大小，用于诊断页显示缓存与日志占用。
 *
 * @return 累计字节数；目录不可读时返回 0。
 */
private fun dirSizeBytes(dir: File?): Long = dir?.listFiles()?.sumOf { if (it.isFile) it.length() else dirSizeBytes(it) } ?: 0L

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
            //
            // ### 为什么用 LaunchedEffect 而不是 produceState(key)
            // 旧实现是 `produceState(0L, refreshToken)`。清理完成后 refreshToken 确实变了，
            // 但清理那一刻 Coil 的 diskCache.clear() 与 File.deleteRecursively 是异步生效的，
            // 立刻统计会读到「还没删完」的旧大小，界面看起来没更新 —— 用户报的
            // 「实际占用缓存并没有实时显示」就是这个。
            // 现在：refreshToken 变化后先等一下让文件系统稳定，再算，并把结果写进 state。
            var cacheBytes by remember { mutableStateOf(0L) }
            var logBytes by remember { mutableStateOf(0L) }
            LaunchedEffect(refreshToken) {
                // 首次进入立刻算；清理后重算时多等一拍，避免读到删了一半的中间态。
                if (refreshToken > 0) delay(150)
                cacheBytes = withContext(Dispatchers.IO) { dirSizeBytes(ctx.cacheDir) }
                logBytes = withContext(Dispatchers.IO) { dirSizeBytes(File(ctx.filesDir, "logs")) }
            }
            // 清除缓存与清除日志是两个独立入口，互不牵连。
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
            // 调试版才有这一行：release 变体里 DebugSeedEntry 是空实现，
            // 连「灌示例数据」的代码与素材都不在包里。
            DebugSeedEntry()
        }
        SettingsBottomSpacer()
    }
}
