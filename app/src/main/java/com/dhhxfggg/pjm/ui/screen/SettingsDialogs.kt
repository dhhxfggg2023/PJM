package com.dhhxfggg.pjm.ui.screen

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.BiliBridge
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ShareUtils
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCheckbox
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

@Composable
internal fun BiliScanResultDialog(
    items: List<BiliBridge.BiliCacheItem>,
    onDismiss: () -> Unit,
    onConfirm: (List<BiliBridge.BiliCacheItem>) -> Unit,
) {
    // remember 必须以 items 为 key：重新扫描得到新结果时若不重建，选中集合里仍是
    // 上一批的陈旧对象，既勾不上新项，也可能把已不存在的项带进导入列表。
    //
    // 默认**不勾选**：扫出几百个缓存视频时，弹窗一打开就「全部导入」是危险的默认状态（#254）。
    val selectedItems = remember(items) { mutableStateListOf<BiliBridge.BiliCacheItem>() }
    // 勾选判定用路径集合，避免行内对 SnapshotStateList 做线性扫描（全选后列表可达上万项）
    val selectedKeys by remember { derivedStateOf { selectedItems.mapTo(HashSet()) { it.videoM4s.toString() } } }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_bili_detected),
        confirmButton = {
            // 「立即导入」是弹窗的唯一主操作，走主操作档。
            PrimaryActionButton(
                text = stringResource(R.string.action_import_bili_now),
                enabled = selectedItems.isNotEmpty(),
                onClick = { onConfirm(selectedItems.toList()) },
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.dialog_msg_bili_found_count, items.size), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(PjmSpacing.Small))
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(PjmSpacing.Small)) {
                // 用 items(key = ...) 而非 items(count)：索引身份在列表变化时会让行状态错位，
                // 也无法复用已组合的项。
                items(items, key = { it.videoM4s.toString() }) { item ->
                    val isSelected = item.videoM4s.toString() in selectedKeys
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val index = selectedItems.indexOfFirst { it.videoM4s == item.videoM4s }
                                    if (index >= 0) selectedItems.removeAt(index) else selectedItems.add(item)
                                }.padding(vertical = PjmSpacing.Hair),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PjmCheckbox(checked = isSelected, onCheckedChange = null)
                        Spacer(Modifier.width(PjmSpacing.Small))
                        Column {
                            Text(item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            item.partName?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BiliMergedResultDialog(
    items: List<BiliBridge.MergedVideoItem>,
    onDismiss: () -> Unit,
    onConfirm: (List<BiliBridge.MergedVideoItem>) -> Unit,
) {
    // 同上：remember 以 items 为 key，且用稳定 key 标识行，避免选中集合与行状态错位。
    // 默认不勾选：与上面未合并视频弹窗一致，避免「打开即全部导入」（#254）。
    val selectedItems = remember(items) { mutableStateListOf<BiliBridge.MergedVideoItem>() }
    val selectedKeys by remember { derivedStateOf { selectedItems.mapTo(HashSet()) { it.uri.toString() } } }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_bili_merged_detected),
        confirmButton = {
            // 「导入合并后的视频」同样是弹窗唯一主操作，走主操作档，与上一个弹窗保持一致。
            PrimaryActionButton(
                text = stringResource(R.string.action_import_bili_merged_now),
                enabled = selectedItems.isNotEmpty(),
                onClick = { onConfirm(selectedItems.toList()) },
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss) },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.dialog_msg_bili_merged_found_count, items.size), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(PjmSpacing.Small))
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(PjmSpacing.Small)) {
                items(items, key = { it.uri.toString() }) { item ->
                    val isSelected = item.uri.toString() in selectedKeys
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val index = selectedItems.indexOfFirst { it.uri == item.uri }
                                    if (index >= 0) selectedItems.removeAt(index) else selectedItems.add(item)
                                }.padding(vertical = PjmSpacing.Hair),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PjmCheckbox(checked = isSelected, onCheckedChange = null)
                        Spacer(Modifier.width(PjmSpacing.Small))
                        Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/**
 * 导出诊断日志：业务日志 + 错误日志（E 级堆栈与崩溃上下文）各生成一份快照再一起分享。
 *
 * 旧实现只把业务日志原文件交给系统分享：错误日志里的崩溃堆栈恰恰是排查闪退最需要的，
 * 却从未被导出；而且原文件在分享期间可能被滚动/清空，接收方会读到半截。
 * 快照写到 FileProvider 暴露的 log_exports/，保留 24 小时后由缓存清理回收；
 * 两份日志中只有一份存在时只分享存在的那份，一份都没有才提示"日志尚未生成"。
 */
internal fun exportPjmLogs(
    context: Context,
    chooserTitle: String,
    errorMsg: String,
) {
    try {
        val logs =
            PjmLogger
                .exportSnapshot(context)
                .filter { it.isFile && it.length() > 0 }
        if (logs.isEmpty()) {
            val anySource = listOf(PjmLogger.getLogFile(), PjmLogger.getErrorLogFile()).any { it != null && it.exists() && it.length() > 0 }
            AppNoticeBus.warning(title = context.getString(if (anySource) R.string.toast_log_export_failed else R.string.toast_log_not_generated))
            return
        }
        val chooser = ShareUtils.createShareChooserForFiles(context, logs, chooserTitle, "text/plain", multiple = logs.size > 1)
        if (chooser == null) {
            AppNoticeBus.warning(title = context.getString(R.string.toast_share_nothing_available))
            return
        }
        context.startActivity(chooser.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    } catch (
        e: Exception,
    ) {
        PjmLogger.e("SettingsScreen", "Log export failed", e)
        AppNoticeBus.warning(title = "$errorMsg: ${e.message}")
    }
}
