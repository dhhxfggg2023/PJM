package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 本地 `.pjmplugin` 导入前的确认弹窗（S22）。
 *
 * 旧行为：系统选择器选中文件后立刻 `manager.install(stream)`，包内的 DEX/网络主机声明对用户不可见。
 * 现在先只读预览包声明，展示名称/版本/说明/可访问主机/DEX 数量与体积以及代码执行风险提示，
 * 用户确认后才导入；取消只关闭，不写任何磁盘。若已安装同 id 插件则明确提示将升级替换。
 */
@Composable
internal fun PjmPluginImportConfirmDialog(
    preview: PjmPluginInstaller.Preview.Ok,
    existingVersion: String?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val manifest = preview.manifest
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.pjm_plugin_import_confirm_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.pjm_plugin_import_confirm_action),
                onClick = onConfirm,
            )
        },
        dismissButton = { TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss) },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(manifest.name + " v" + manifest.version, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(PjmSpacing.Tight))
            Text(manifest.description, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(PjmSpacing.Small))
            Text(
                stringResource(R.string.pjm_plugin_hosts) + ": " + manifest.allowHosts.joinToString(", "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.pjm_plugin_import_confirm_dex, manifest.dexFiles.size, FileUtils.formatFileSize(preview.dexBytes)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!existingVersion.isNullOrEmpty()) {
                Spacer(Modifier.height(PjmSpacing.Small))
                Text(
                    stringResource(R.string.pjm_plugin_import_confirm_upgrade, existingVersion),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(PjmSpacing.Small))
            Text(
                stringResource(R.string.pjm_plugin_import_confirm_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
