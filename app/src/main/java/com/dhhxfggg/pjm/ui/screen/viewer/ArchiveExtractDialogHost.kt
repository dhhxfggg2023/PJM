package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.FileViewerViewModel
import com.dhhxfggg.pjm.ui.viewmodel.extractArchiveToCabinet

/** 详情弹窗的补充说明：.pjm 容器与可浏览压缩包分别提示 */
@Composable
internal fun ArchiveDetailHint(entity: FileEntity) {
    if (entity.extension != "pjm" && !isBrowsableArchive(entity.name)) return
    Spacer(modifier = Modifier.height(PjmSpacing.ScreenGutter))
    Text(
        text =
            if (entity.extension == "pjm") {
                stringResource(R.string.msg_pjm_archive_info)
            } else {
                stringResource(R.string.archive_extract_password_hint, FileUtils.normalizedDisplayName(entity))
            },
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelSmall,
    )
}

/** 资源柜压缩包解压入口：在独立文件里绑定 ViewModel，避免 FileViewerScreen 增长 */
@Composable
internal fun ArchiveExtractAction(
    entity: FileEntity,
    onDismiss: () -> Unit,
) {
    val fileViewModel: FileViewerViewModel = hiltViewModel()
    ArchiveExtractAction(
        entity = entity,
        onExtract = { target, pwd -> fileViewModel.extractArchiveToCabinet(target, pwd) },
        onDismiss = onDismiss,
    )
}

/** 详情弹窗里的「解压到资源柜」主操作：就地管理密码输入与确认 */
@Composable
internal fun ArchiveExtractAction(
    entity: FileEntity,
    onExtract: (FileEntity, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var target by remember { mutableStateOf<FileEntity?>(null) }
    var input by remember { mutableStateOf("") }
    PrimaryActionButton(
        text = stringResource(R.string.action_extract_to_cabinet),
        onClick = {
            onDismiss()
            target = entity
            input = ""
        },
    )
    target?.let { pending ->
        ArchiveExtractPasswordDialog(
            archiveName = FileUtils.normalizedDisplayName(pending),
            passwordInput = input,
            onPasswordInput = { input = it },
            onConfirm = {
                val password = input
                target = null
                input = ""
                onExtract(pending, password.ifEmpty { null })
            },
            onDismiss = {
                target = null
                input = ""
            },
        )
    }
}

/** 手动解压资源柜压缩包时的密码对话框（空密码表示按明文/已保存密码尝试） */
@Composable
internal fun ArchiveExtractPasswordDialog(
    archiveName: String,
    passwordInput: String,
    onPasswordInput: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.archive_need_password),
        confirmButton = { PrimaryActionButton(text = stringResource(R.string.action_confirm), onClick = onConfirm) },
        dismissButton = { TextActionButton(text = stringResource(R.string.action_close), onClick = onDismiss) },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.archive_extract_password_hint, archiveName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(PjmSpacing.Section))
            PjmTextField(
                value = passwordInput,
                onValueChange = onPasswordInput,
                placeholder = stringResource(R.string.archive_password_hint),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
