package com.dhhxfggg.pjm.ui.screen

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.ManagedAppEntity
import com.dhhxfggg.pjm.domain.service.TakeoverBackgroundPermission
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCheckbox
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.viewmodel.InstalledApp
import com.dhhxfggg.pjm.ui.viewmodel.TakeoverViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「应用接管」设置页。
 *
 * 只做三件事：
 * 1. 说清这个功能会怎么处理文件（删除原文件，失败会通知）；
 * 2. 列出已接管的应用（图标 + 名称），每行可移除；
 * 3. 把「已入库但原文件没删掉」的失败数量摆出来，不让它悄悄发生。
 *
 * 列表默认为空：接管由用户逐个添加，不默认替用户做主。
 */
@Composable
internal fun AppsTakeoverSettings(takeoverViewModel: TakeoverViewModel) {
    val context = LocalContext.current
    val enabled by takeoverViewModel.enabled.collectAsStateWithLifecycle()
    val managedApps by takeoverViewModel.managedApps.collectAsStateWithLifecycle()
    val deleteFailures by takeoverViewModel.deleteFailures.collectAsStateWithLifecycle()
    val importFailures by takeoverViewModel.importFailures.collectAsStateWithLifecycle()

    var showPicker by remember { mutableStateOf(false) }
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.takeover_section_intro)) {
            Text(
                text =
                    if (supported) {
                        stringResource(R.string.takeover_explanation)
                    } else {
                        stringResource(R.string.takeover_requires_android10)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact),
            )
        }

        SettingsCategory(title = stringResource(R.string.takeover_section_switch)) {
            SettingsSwitch(
                icon = Lucide.Power,
                title = stringResource(R.string.takeover_switch_title),
                description = stringResource(R.string.takeover_switch_desc),
                checked = enabled,
                onCheckedChange = { takeoverViewModel.setEnabled(it) },
            )
            if (!enabled) {
                Text(
                    text = stringResource(R.string.takeover_switch_off_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact),
                )
            }
        }

        SettingsCategory(title = stringResource(R.string.takeover_section_apps)) {
            // 「添加应用」放在最上面：应用一多，按钮会被压到列表底部，既难点到又容易误触删除
            SettingsButton(
                icon = Lucide.Plus,
                title = stringResource(R.string.takeover_add_app),
                description = stringResource(R.string.takeover_add_app_desc),
                onClick = { showPicker = true },
                accent = PresetDustyBlue,
            )
            if (managedApps.isEmpty()) {
                Text(
                    text = stringResource(R.string.takeover_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact),
                )
            } else {
                managedApps.forEach { app ->
                    ManagedAppRow(
                        app = app,
                        active = enabled,
                        onRemove = { takeoverViewModel.removeApp(app.packageName) },
                    )
                }
            }
        }

        // 后台运行白名单：接管依赖它 —— 不授权时进程一旦被 ROM 冻结，
        // ContentObserver 就不再回调，只能等 15 分钟的兜底唤醒。
        // 进页面若未授权就直接调系统弹窗，被拒后不再反复弹（由 request 限流）。
        // 返回页面时用 ON_RESUME 重查一次，用户点完「允许」后这块会自动消失。
        var backgroundExempt by remember { mutableStateOf(TakeoverBackgroundPermission.isExempt(context)) }
        var backgroundStatus by remember { mutableStateOf(takeoverViewModel.backgroundStatus()) }
        LifecycleResumeEffect(Unit) {
            backgroundExempt = TakeoverBackgroundPermission.isExempt(context)
            backgroundStatus = takeoverViewModel.backgroundStatus()
            onPauseOrDispose { }
        }
        LaunchedEffect(managedApps.isNotEmpty()) {
            if (managedApps.isNotEmpty() && !backgroundExempt) {
                TakeoverBackgroundPermission.request(context)
            }
        }

        if (enabled && managedApps.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val lastScanAt = backgroundStatus.lastScanAt
            val scanAgeMin = if (lastScanAt > 0L) ((now - lastScanAt) / 60_000L).toInt() else -1
            // 5 分钟内有过扫描即视为「在跑」：定时兜底 3 分钟一轮，另留两分钟抖动余量
            val running = scanAgeMin in 0..5
            val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
            SettingsCategory(title = stringResource(R.string.takeover_background_title)) {
                StatusLine(
                    text =
                        stringResource(
                            if (backgroundExempt) R.string.takeover_status_battery_ok else R.string.takeover_status_battery_off,
                        ),
                    ok = backgroundExempt,
                )
                StatusLine(
                    text =
                        if (lastScanAt <= 0L) {
                            stringResource(R.string.takeover_status_no_scan)
                        } else {
                            stringResource(
                                R.string.takeover_status_last_scan,
                                timeFormat.format(Date(lastScanAt)),
                                scanAgeMin.coerceAtLeast(0),
                            )
                        },
                    ok = running,
                )
                StatusLine(
                    text =
                        if (backgroundStatus.gapCount <= 0) {
                            stringResource(R.string.takeover_status_no_gap)
                        } else {
                            stringResource(
                                R.string.takeover_status_gap,
                                backgroundStatus.gapCount,
                                if (backgroundStatus.lastGapAt > 0L) {
                                    timeFormat.format(Date(backgroundStatus.lastGapAt))
                                } else {
                                    "—"
                                },
                                (backgroundStatus.lastGapMs / 60_000L).toInt().coerceAtLeast(1),
                            )
                        },
                    ok = backgroundStatus.gapCount <= 0,
                )
                Text(
                    text =
                        when {
                            running -> stringResource(R.string.takeover_status_verdict_ok)
                            lastScanAt <= 0L -> stringResource(R.string.takeover_status_verdict_none)
                            else -> stringResource(R.string.takeover_status_verdict_bad, scanAgeMin)
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (running) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Tight),
                )
                Text(
                    text = stringResource(R.string.takeover_status_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
                )
                if (!backgroundExempt) {
                    SettingsButton(
                        icon = Lucide.ShieldAlert,
                        title = stringResource(R.string.takeover_background_allow),
                        description = stringResource(R.string.takeover_background_allow_desc),
                        onClick = { TakeoverBackgroundPermission.request(context, force = true) },
                    )
                }
                SettingsButton(
                    icon = Lucide.Settings,
                    title = stringResource(R.string.takeover_background_battery_page),
                    description = stringResource(R.string.takeover_background_battery_page_desc),
                    onClick = { TakeoverBackgroundPermission.openBatteryPage(context) },
                )
            }
        }

        if (deleteFailures > 0 || importFailures > 0) {
            SettingsCategory(title = stringResource(R.string.takeover_section_failures)) {
                if (deleteFailures > 0) {
                    FailureLine(
                        icon = Lucide.ShieldAlert,
                        text = stringResource(R.string.takeover_failure_delete_count, deleteFailures),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (importFailures > 0) {
                    FailureLine(
                        icon = Lucide.ShieldAlert,
                        text = stringResource(R.string.takeover_failure_import_count, importFailures),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SettingsButton(
                    icon = Lucide.Eraser,
                    title = stringResource(R.string.takeover_clear_failures),
                    onClick = { takeoverViewModel.clearFailureRecords() },
                )
            }
        }

        // 末尾留白：底栏是浮在内容之上的透明胶囊，没有这段垫高时
        // 最后一块（失败记录、清除按钮）会被底栏挡住，既看不到也点不到。
        SettingsBottomSpacer()
    }

    if (showPicker) {
        TakeoverAppPickerDialog(
            managedApps = managedApps,
            takeoverViewModel = takeoverViewModel,
            onDismiss = { showPicker = false },
        )
    }
}

/**
 * 状态行：状态图标 + 一行说明。
 *
 * @param ok true 显示对勾，false 显示警告
 */
@Composable
private fun StatusLine(
    text: String,
    ok: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (ok) Lucide.CircleCheck else Lucide.ShieldAlert,
            contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(PjmSpacing.Small))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 已接管的一行：图标 + 应用名 + 包名 + 移除按钮。
 * 没有单独的开关，移除即等于停用该应用。
 */
@Composable
private fun ManagedAppRow(
    app: ManagedAppEntity,
    active: Boolean,
    onRemove: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                // 总开关关掉后这些应用不再被接管，整行置灰提示状态
                .alpha(if (active) 1f else 0.38f)
                .padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(
            packageName = app.packageName,
            modifier = Modifier.size(40.dp).clip(AppShapes.item),
        )
        Spacer(Modifier.width(PjmSpacing.Roomy))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 移除单个接管应用：走统一图标档，中性色不抢注意力；
        // 「移除」的语义由 contentDescription 承担，读屏能念出来。
        PjmIconButton(
            icon = Lucide.X,
            contentDescription = stringResource(R.string.takeover_remove_app),
            onClick = onRemove,
            iconSize = PjmIconSize.Button,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FailureLine(
    icon: ImageVector,
    text: String,
    color: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Small),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(PjmSpacing.Compact))
        Text(text = text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

/**
 * 选择应用弹窗。
 *
 * 先显示、再加载：弹窗立刻出现，列表在后台线程读 PackageManager
 * （上百个应用时同步读会卡住第一帧），读取期间显示加载状态。
 * 已接管的包名不会重复出现在候选里，勾选后一次性添加。
 */
@Composable
private fun TakeoverAppPickerDialog(
    managedApps: List<ManagedAppEntity>,
    takeoverViewModel: TakeoverViewModel,
    onDismiss: () -> Unit,
) {
    var installed by remember { mutableStateOf<List<InstalledApp>?>(null) }
    LaunchedEffect(Unit) {
        installed = takeoverViewModel.loadInstalledUserApps()
    }
    val managedPackages = remember(managedApps) { managedApps.mapTo(HashSet()) { it.packageName } }
    val available =
        remember(installed, managedPackages) {
            installed?.filter { it.packageName !in managedPackages }.orEmpty()
        }
    var selected by remember { mutableStateOf(emptySet<String>()) }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.takeover_picker_title),
        confirmButton = {
            // 「添加 N 个应用」是选择弹窗的唯一主操作，走主操作档。
            PrimaryActionButton(
                text = stringResource(R.string.takeover_picker_add, selected.size),
                enabled = selected.isNotEmpty(),
                onClick = {
                    selected.forEach { packageName ->
                        available
                            .firstOrNull { it.packageName == packageName }
                            ?.let { takeoverViewModel.addApp(it.packageName, it.label) }
                    }
                    onDismiss()
                },
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            when {
                installed == null ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PjmCircularProgress(size = 18.dp, strokeWidth = PjmStroke.Emphasis)
                        Spacer(Modifier.width(PjmSpacing.Normal))
                        Text(stringResource(R.string.takeover_picker_loading), style = MaterialTheme.typography.bodySmall)
                    }

                available.isEmpty() ->
                    Text(
                        stringResource(R.string.takeover_picker_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                else -> {
                    Text(
                        stringResource(R.string.takeover_picker_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(PjmSpacing.Small))
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(PjmSpacing.Micro),
                    ) {
                        items(available, key = { it.packageName }) { app ->
                            val checked = app.packageName in selected
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(MaterialTheme.shapes.medium)
                                        .clickable {
                                            selected =
                                                if (checked) {
                                                    selected - app.packageName
                                                } else {
                                                    selected + app.packageName
                                                }
                                        }.padding(vertical = PjmSpacing.Tight, horizontal = PjmSpacing.Hair),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PjmCheckbox(checked = checked, onCheckedChange = null)
                                Spacer(Modifier.width(PjmSpacing.Small))
                                AppIcon(
                                    packageName = app.packageName,
                                    modifier = Modifier.size(32.dp).clip(AppShapes.chip),
                                )
                                Spacer(Modifier.width(PjmSpacing.Compact))
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 应用图标：按行懒加载。
 *
 * 百来个应用的图标如果一次性全解码，会白占几十 MB 内存；这里每行只解自己的，
 * 且只在 IO 线程解码（getApplicationIcon 会读 APK 资源，不是免费操作）。
 * 解码失败（应用已卸载）时留一个同尺寸占位块，行高不跳。
 */
@Composable
private fun AppIcon(
    packageName: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(initialValue = null, packageName) {
        value =
            withContext(Dispatchers.IO) {
                runCatching {
                    val drawable = context.packageManager.getApplicationIcon(packageName)
                    drawable.toBitmap(width = 96, height = 96, config = Bitmap.Config.ARGB_8888).asImageBitmap()
                }.getOrNull()
            }
    }
    val currentIcon = icon
    if (currentIcon != null) {
        Image(bitmap = currentIcon, contentDescription = null, modifier = modifier)
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        ) {}
    }
}
