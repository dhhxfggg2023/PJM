package com.dhhxfggg.pjm.ui.screen

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.composables.icons.lucide.FolderLock
import com.composables.icons.lucide.Images
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Settings
import com.composables.icons.lucide.ShieldCheck
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.service.TakeoverBackgroundPermission
import com.dhhxfggg.pjm.domain.util.PermissionManager
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest

/**
 * 应用接管页的权限状态卡：只在用户主动点击按钮时申请权限，绝不自动弹框。
 *
 * 清楚区分两种授权路线：
 * 1. 媒体读取权限（运行时弹窗）：能把图片/视频/音频收进库；删除原件由系统确认或手动处理。
 * 2. 所有文件访问（系统设置页）：完整接管，入库与清理原件全自动。
 *
 * 后台运行（电池优化白名单）同样只在点击时弹出请求。
 */
@Composable
internal fun TakeoverPermissionSection(enabled: Boolean) {
    val context = LocalContext.current
    val activity = context as? Activity
    var refreshTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refreshTick++
        onPauseOrDispose { }
    }

    val snapshot =
        remember(refreshTick) {
            mapOf(
                "allFiles" to PermissionManager.hasAllFilesAccess(context),
                "media" to PermissionManager.hasMediaReadAccess(context),
                "partialMedia" to PermissionManager.hasPartialMediaAccess(context),
                "legacy" to PermissionManager.hasLegacyStorageAccess(context),
                "battery" to TakeoverBackgroundPermission.isExempt(context),
            )
        }
    val hasAllFiles = snapshot.getValue("allFiles")
    val hasMedia = snapshot.getValue("media")
    val partialMedia = snapshot.getValue("partialMedia")
    val batteryExempt = snapshot.getValue("battery")

    val mediaLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshTick++
        }

    val mediaStatusText =
        when {
            hasAllFiles -> stringResource(R.string.takeover_perm_read_via_all_files)
            hasMedia -> stringResource(R.string.takeover_perm_read_granted)
            partialMedia -> stringResource(R.string.takeover_perm_read_partial)
            else -> stringResource(R.string.takeover_perm_read_missing)
        }

    SettingsCategory(title = stringResource(R.string.takeover_perm_card_title)) {
        Text(
            text = stringResource(R.string.takeover_perm_card_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.CardPadding, vertical = PjmSpacing.Tight),
        )
        SettingsButton(
            icon = Lucide.Images,
            title = stringResource(R.string.takeover_perm_read_title),
            description = mediaStatusText,
            onClick = {
                when {
                    hasMedia || hasAllFiles -> PermissionManager.openAppDetailsSettings(context)
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.R ->
                        mediaLauncher.launch(PermissionManager.mediaReadPermissions())
                    else ->
                        mediaLauncher.launch(PermissionManager.mediaReadRequestPermissions())
                }
            },
            accent = if (hasAllFiles || hasMedia) PresetForest else PresetDustyBlue,
        )
        SettingsButton(
            icon = if (hasAllFiles) Lucide.ShieldCheck else Lucide.FolderLock,
            title = stringResource(R.string.takeover_perm_all_files_title),
            description =
                stringResource(
                    if (hasAllFiles) R.string.takeover_perm_all_files_granted else R.string.takeover_perm_all_files_missing,
                ),
            onClick = { PermissionManager.openAllFilesAccessSettings(context) },
            accent = if (hasAllFiles) PresetForest else PresetDustyBlue,
        )
        SettingsButton(
            icon = Lucide.Settings,
            title = stringResource(R.string.takeover_background_allow),
            description =
                stringResource(
                    if (batteryExempt) R.string.takeover_status_battery_ok else R.string.takeover_perm_battery_missing,
                ),
            onClick = { TakeoverBackgroundPermission.request(context, force = true) },
            accent = if (batteryExempt) PresetForest else null,
        )
        if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && enabled) {
            // 保留跳转应用详情入口给需要查看「自启动 / 后台高耗电」定制开关的用户（仅点击触发）
            TextActionButton(text = stringResource(R.string.takeover_open_app_details), onClick = { PermissionManager.openAppDetailsSettings(activity) })
        }
    }
}

/**
 * 设置首页「文件与系统权限」集中管理页：只展示状态与入口，一切申请都由用户点击触发。
 */
@Composable
internal fun FileAccessPermissionsPage() {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refreshTick++
        onPauseOrDispose { }
    }
    val hasAllFiles = remember(refreshTick) { PermissionManager.hasAllFilesAccess(context) }
    val hasMedia = remember(refreshTick) { PermissionManager.hasMediaReadAccess(context) }
    val partialMedia = remember(refreshTick) { PermissionManager.hasPartialMediaAccess(context) }
    val batteryExempt = remember(refreshTick) { TakeoverBackgroundPermission.isExempt(context) }
    val canInstallApks =
        remember(refreshTick) {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()
        }

    val mediaLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshTick++
        }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)),
            shape = AppShapes.card,
        ) {
            Text(
                text = stringResource(R.string.file_perm_page_intro),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(PjmSpacing.CardPadding),
            )
        }
        SettingsCategory(title = stringResource(R.string.file_perm_cat_storage)) {
            SettingsSwitch(
                icon = Lucide.Images,
                title = stringResource(R.string.file_perm_media_title),
                description =
                    stringResource(
                        when {
                            hasAllFiles -> R.string.takeover_perm_read_via_all_files
                            hasMedia -> R.string.file_perm_media_granted_desc
                            partialMedia -> R.string.takeover_perm_read_partial
                            else -> R.string.file_perm_media_missing_desc
                        },
                    ),
                checked = hasAllFiles || hasMedia,
                onCheckedChange = {
                    if (it) {
                        mediaLauncher.launch(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                PermissionManager.mediaReadRequestPermissions()
                            } else {
                                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                            },
                        )
                    } else {
                        PermissionManager.openAppDetailsSettings(context)
                    }
                },
            )
            SettingsSwitch(
                icon = Lucide.FolderLock,
                title = stringResource(R.string.file_perm_all_files_title),
                description = stringResource(if (hasAllFiles) R.string.takeover_perm_all_files_granted else R.string.file_perm_all_files_missing_desc),
                checked = hasAllFiles,
                onCheckedChange = { target ->
                    if (target) PermissionManager.openAllFilesAccessSettings(context) else PermissionManager.openAppDetailsSettings(context)
                },
            )
        }
        SettingsCategory(title = stringResource(R.string.file_perm_cat_system)) {
            SettingsSwitch(
                icon = Lucide.Settings,
                title = stringResource(R.string.takeover_background_allow),
                description =
                    stringResource(
                        if (batteryExempt) R.string.takeover_status_battery_ok else R.string.takeover_perm_battery_missing,
                    ),
                checked = batteryExempt,
                onCheckedChange = {
                    if (it) TakeoverBackgroundPermission.request(context, force = true) else PermissionManager.openAppDetailsSettings(context)
                },
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                SettingsSwitch(
                    icon = Lucide.Settings,
                    title = stringResource(R.string.file_perm_install_apks_title),
                    description =
                        stringResource(
                            if (canInstallApks) R.string.file_perm_install_apks_granted else R.string.file_perm_install_apks_missing,
                        ),
                    checked = canInstallApks,
                    onCheckedChange = {
                        val intent =
                            Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                                data = android.net.Uri.parse("package:" + context.packageName)
                            }
                        runCatching { context.startActivity(intent) }
                    },
                )
            }
        }
        PrimaryActionButton(
            text = stringResource(R.string.file_perm_manage_in_system),
            icon = Lucide.Settings,
            onClick = { PermissionManager.openAppDetailsSettings(context) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small),
        )
        SettingsBottomSpacer()
    }
}
