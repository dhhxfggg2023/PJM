@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import com.composables.icons.lucide.ChevronLeft
import com.composables.icons.lucide.File
import com.composables.icons.lucide.Folder
import com.composables.icons.lucide.Image
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/** 浏览页内的一行目录/文件条目（目录与图片使用区分色，尺寸用统一图标令牌） */
@Composable
internal fun ArchiveEntryRow(
    row: ArchiveBrowser.ArchiveEntry,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.Roomy),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon =
            when {
                row.isDirectory -> Lucide.Folder
                FileUtils.isImageFile(row.name) -> Lucide.Image
                else -> Lucide.File
            }
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint =
                when {
                    row.isDirectory -> MaterialTheme.colorScheme.primary
                    FileUtils.isImageFile(row.name) -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            modifier = Modifier.size(PjmIconSize.Prominent),
        )
        Spacer(Modifier.width(PjmSpacing.ScreenGutter))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!row.isDirectory && row.size > 0) {
                Text(
                    text = FileUtils.formatFileSize(row.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 打开加密条目时的密码输入。
 *
 * 与「整包加密头」那种进入即拦截不同：这里已经能看到目录与文件名了，
 * 用户是**主动点开某一个文件**才被问密码 —— 这也正是文件管理器的行为。
 */
@Composable
internal fun ArchiveEntryPasswordPrompt(
    entryPath: String,
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
    passwordWrong: Boolean = false,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.archive_need_password)) },
                navigationIcon = {
                    PjmIconButton(
                        icon = Lucide.ChevronLeft,
                        contentDescription = stringResource(R.string.action_back),
                        onClick = onCancel,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(PjmSpacing.Panel),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = entryPath.substringAfterLast('/'),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            Text(
                text = if (passwordWrong) stringResource(R.string.error_extract_password_wrong, entryPath.substringAfterLast('/')) else stringResource(R.string.archive_entry_password_hint),
                style = MaterialTheme.typography.bodySmall,
                color = if (passwordWrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Section))
            PjmTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = stringResource(R.string.archive_password_hint),
                isError = passwordWrong,
                keyboardOptions =
                    androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                        autoCorrectEnabled = false,
                    ),
                keyboardActions =
                    androidx.compose.foundation.text.KeyboardActions(
                        onDone = { if (value.isNotEmpty()) onSubmit() },
                    ),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(PjmSpacing.Section))
            PrimaryActionButton(
                text = stringResource(R.string.action_confirm),
                onClick = onSubmit,
            )
        }
    }
}
