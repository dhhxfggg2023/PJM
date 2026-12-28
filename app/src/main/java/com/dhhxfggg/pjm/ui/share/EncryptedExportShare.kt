@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.share

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.composables.icons.lucide.Lock
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Share2
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.EncryptedExport
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ShareUtils
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 分享菜单的两种出口：直接分享原文件，或先加密成带密码的 ZIP 再分享。
 *
 * 两者**并排**呈现（不是把加密导出藏进二级菜单）：用户选「分享」时就要看到
 * 「直接分享」与「导出带密码加密包」两种同级选择，前者是主操作，后者是次操作。
 * 原文件在两种路径下都不被修改；加密包只写到缓存目录再由系统分享面板发出去。
 */
@Composable
internal fun ShareChoiceDialog(
    onSharePlain: () -> Unit,
    onExportEncrypted: () -> Unit,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.share_choice_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.share_choice_plain),
                icon = Lucide.Share2,
                modifier = Modifier.fillMaxWidth(),
                onClick = onSharePlain,
            )
        },
        extraButton = {
            TonalActionButton(
                text = stringResource(R.string.encrypted_export_action),
                icon = Lucide.Lock,
                modifier = Modifier.fillMaxWidth(),
                onClick = onExportEncrypted,
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    ) {
        Text(
            text = stringResource(R.string.share_choice_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 「导出带密码加密包」的口令输入弹窗：确认后调用 [EncryptedExport.export] 生成 AES-256 ZIP，
 * 并立即打开系统分享面板。口令只用于本次加密，不保存、不写日志。
 *
 * @param appContext 已按当前应用语言包好的 Context（用于后台协程里取本地化提示）
 * @param entries 待加密条目（源文件 + 期望显示名）
 */
@Composable
internal fun EncryptedExportPasswordDialog(
    appContext: Context,
    entries: List<EncryptedExport.Entry>,
    onDismiss: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.encrypted_export_password_label, EncryptedExport.MIN_PASSWORD_LENGTH)
    val tooShort = stringResource(R.string.encrypted_export_password_too_short, EncryptedExport.MIN_PASSWORD_LENGTH)
    val problem = if (password.isEmpty()) null else EncryptedExport.validatePassword(password)
    PjmAeroDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = stringResource(R.string.encrypted_export_title),
        icon = { Icon(Lucide.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.encrypted_export_confirm),
                enabled = password.isNotEmpty() && problem == null && !busy,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (busy) return@PrimaryActionButton
                    busy = true
                    val secret = password
                    // 立即清空界面上的明文；真正使用中的副本只在 export 的局部变量里，用完清零
                    password = ""
                    // 弹窗在 busy 期间保持组合，scope 存活到导出与分享完成；完成后自动关闭
                    scope.launch {
                        try {
                            shareEncryptedExport(appContext, entries, secret)
                        } finally {
                            busy = false
                            onDismiss()
                        }
                    }
                },
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.action_cancel),
                enabled = !busy,
                onClick = onDismiss,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.encrypted_export_desc, entries.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Normal))
            PjmTextField(
                value = password,
                onValueChange = { password = it },
                singleLine = true,
                enabled = !busy,
                isError = problem != null,
                supportingText = if (problem != null) tooShort else null,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
            if (busy) {
                Spacer(Modifier.height(PjmSpacing.Normal))
                PjmCircularProgress(modifier = Modifier.size(PjmSpacing.Panel))
            }
        }
    }
}

/**
 * 文件库页的分享对话框宿主：方式选择弹窗 + 口令输入弹窗。
 *
 * 状态仍由页面持有（[choiceVisible]、[entries]），这里只负责呈现与回调转发，
 * 避免页面本身继续膨胀。
 */
@Composable
internal fun EncryptedExportDialogs(
    appContext: Context,
    choiceVisible: Boolean,
    entries: List<EncryptedExport.Entry>?,
    onSharePlain: () -> Unit,
    onExportEncrypted: () -> Unit,
    onDismissChoice: () -> Unit,
    onDismissPassword: () -> Unit,
) {
    if (choiceVisible) {
        ShareChoiceDialog(
            onSharePlain = onSharePlain,
            onExportEncrypted = onExportEncrypted,
            onDismiss = onDismissChoice,
        )
    }
    entries?.let { list ->
        EncryptedExportPasswordDialog(
            appContext = appContext,
            entries = list,
            onDismiss = onDismissPassword,
        )
    }
}

/**
 * 执行加密导出并打开系统分享面板。失败时用应用内提示告知，不留半成品文件。
 *
 * 供 [EncryptedExportPasswordDialog] 与测试调用；可被取消（取消异常原样上抛）。
 */
internal suspend fun shareEncryptedExport(
    appContext: Context,
    entries: List<EncryptedExport.Entry>,
    password: String,
) {
    val result =
        try {
            EncryptedExport.export(appContext, entries, password)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    val file = result.getOrNull()
    if (file == null) {
        PjmLogger.w("EncryptedExportShare", "加密导出失败：${result.exceptionOrNull()?.message}")
        withContext(Dispatchers.Main) { AppNoticeBus.warning(title = appContext.getString(R.string.encrypted_export_failed)) }
        return
    }
    withContext(Dispatchers.Main) {
        val chooser = ShareUtils.createShareChooser(appContext, file, appContext.getString(R.string.encrypted_export_chooser_title), "application/zip")
        if (chooser == null) {
            AppNoticeBus.warning(title = appContext.getString(R.string.toast_share_nothing_available))
            return@withContext
        }
        runCatching { appContext.startActivity(chooser.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) }
            .onSuccess { AppNoticeBus.success(title = appContext.getString(R.string.encrypted_export_success)) }
            .onFailure {
                PjmLogger.w("EncryptedExportShare", "无法打开系统分享：${it.message}")
                AppNoticeBus.warning(title = appContext.getString(R.string.encrypted_export_failed))
            }
    }
}

/** 文件库条目 → 加密导出条目：压缩包内名字用界面上的规范显示名（不暴露磁盘 UUID 名） */
internal fun encryptedEntriesForEntities(
    context: Context,
    entities: List<com.dhhxfggg.pjm.data.model.FileEntity>,
): List<EncryptedExport.Entry> =
    entities.map { entity ->
        EncryptedExport.Entry(
            source =
                com.dhhxfggg.pjm.domain.util.FileUtils
                    .obtainNamedShareFile(context, entity),
            entryName =
                com.dhhxfggg.pjm.domain.util.FileUtils
                    .normalizedDisplayName(entity),
        )
    }

/** 发现页条目 → 加密导出条目（直接取当前文件，文件名用实体的显示名） */
internal fun encryptedEntriesForDiscovery(items: List<com.dhhxfggg.pjm.ui.viewmodel.DiscoveryItem>): List<EncryptedExport.Entry> =
    items.map { item ->
        EncryptedExport.Entry(
            source = item.file,
            entryName =
                com.dhhxfggg.pjm.domain.util.FileUtils
                    .normalizedDisplayName(item.entity),
        )
    }
