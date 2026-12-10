package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton

// 完整性检查的结果对话框。
//
// 主按钮按「哪个动作真能解决当前问题」来选，而不是一律给「知道了」：
// 报告了问题却没有可点的解法，等于没报。
//
// 四类结果的严重程度与可修性：
//  1. 磁盘上有、索引里没有（orphans）—— 重建索引能修，且「列表里根本看不到」最严重；
//  2. 有文件没建指纹（unchecked）—— 补建指纹能修；
//  3. 丢失 / 损坏 —— 重建索引修不了，只能如实告知需要重新导入；
//  4. 都没问题。
//
// orphans 排在 unchecked 之前：两者同时存在时先修索引，而重建索引不会清掉指纹，
// 所以这个先后顺序不会让后面的补建白做。

/**
 * 检查没能跑完时的提示。
 *
 * @param message 具体原因。必须由调用方给出 —— 三种「没跑成」的下一步完全不同：
 *   重建失败要去看日志或腾空间、校验被占用要等一会儿再点、
 *   超时要交给它自己跑完。统一一句「请稍后重试」会让用户在同一处反复点。
 */
@Composable
internal fun IntegrityFailedDialog(
    message: String,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_integrity_results),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.action_dismiss), onClick = onDismiss)
        },
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 完整性检查结果。
 *
 * @param results 以问题类别为键的文件列表；null 表示还没结果
 * @param onRepair 重建索引并自动重查
 * @param onComputeFingerprints 补建缺失指纹，完成后由调用方再查一次
 * @param onDismiss 关闭并清掉结果
 */
@Composable
internal fun IntegrityResultDialog(
    results: Map<String, List<FileEntity>>,
    onRepair: () -> Unit,
    onComputeFingerprints: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val missing = results["missing"] ?: emptyList()
    val corrupted = results["corrupted"] ?: emptyList()
    val unchecked = results["unchecked"] ?: emptyList()
    val orphans = results["orphans"] ?: emptyList()
    val fixableByRebuild = orphans.isNotEmpty()
    // 结论只有在「确实比过了」时才算没有问题：未覆盖项也要计入判断，
    // 否则库里一条指纹都没算时 missing/corrupted 为空，会误报「系统一切正常」。
    val nothingWrong = missing.isEmpty() && corrupted.isEmpty() && unchecked.isEmpty() && orphans.isEmpty()
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_integrity_results),
        confirmButton = {
            when {
                fixableByRebuild ->
                    PrimaryActionButton(
                        text = stringResource(R.string.action_repair_now),
                        onClick = onRepair,
                    )
                unchecked.isNotEmpty() ->
                    PrimaryActionButton(
                        text = stringResource(R.string.action_compute_fingerprints),
                        onClick = onComputeFingerprints,
                    )
                else ->
                    TextActionButton(
                        text = stringResource(R.string.action_dismiss),
                        onClick = onDismiss,
                    )
            }
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            when {
                !nothingWrong -> {
                    if (orphans.isNotEmpty()) {
                        Text(
                            stringResource(R.string.msg_integrity_orphans, orphans.size),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (missing.isNotEmpty()) {
                        Text(
                            stringResource(R.string.msg_integrity_missing, missing.size),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (corrupted.isNotEmpty()) {
                        Text(
                            stringResource(R.string.msg_integrity_corrupted, corrupted.size),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    // 文案按**实际存在的每一类**问题分别给，不挑一条讲：
                    // 同时有「丢失」和「损坏」时只讲索引的话，损坏那句永远看不到，
                    // 而修索引并不能修好损坏的内容 —— 用户点完「立即修复」发现数量没变，只能猜。
                    if (fixableByRebuild) {
                        Text(
                            stringResource(R.string.msg_integrity_advice_index),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (corrupted.isNotEmpty()) {
                        if (fixableByRebuild) Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.msg_integrity_advice_corrupted),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    // 有丢失、但没有任何一类「能修」的问题：这时才用通用建议
                    if (!fixableByRebuild && corrupted.isEmpty() && missing.isNotEmpty()) {
                        Text(
                            stringResource(R.string.msg_integrity_advice_missing_only),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    // 未比对的条目与真正的问题并列说明：用户要能一眼看出「结论只覆盖了一部分」
                    if (unchecked.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.msg_integrity_unchecked, unchecked.size),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(stringResource(R.string.msg_integrity_unchecked_advice), style = MaterialTheme.typography.bodySmall)
                    }
                }
                else -> Text(stringResource(R.string.msg_integrity_ok))
            }
        }
    }
}

/**
 * 补建指纹完成后的提示。
 *
 * 文案在点击回调里用 `context.resources` 读：那里不是组合期，不能用 `stringResource`。
 * 用 resources 而不是缓存下来的字符串，是为了跟随当前语言。
 */
internal fun notifyFingerprintsComputed(
    context: android.content.Context,
    ok: Int,
    failed: Int,
) {
    val text =
        if (failed > 0) {
            context.resources.getString(R.string.toast_fingerprints_partial, ok, failed)
        } else {
            context.resources.getString(R.string.toast_fingerprints_done, ok)
        }
    AppNoticeBus.success(title = text)
}
