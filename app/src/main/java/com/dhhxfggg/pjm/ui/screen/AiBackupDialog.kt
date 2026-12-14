package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 备份与恢复：记忆包、冷库、知识包。
 *
 * ### 为什么集中在一个弹窗里
 * 三件事回答的是同一个问题：「我的东西怎么带走、怎么拿回来」。
 * 拆到各自的弹窗里会变成「记忆里有个导出、知识里也有个导出」，
 * 而用户在换机时想的是「一次把它全备份了」。
 *
 * ### 为什么导出走系统分享
 * 导出文件先写进应用缓存，再拉起 ACTION_SEND：用户可以在分享面板里
 * 选「保存到文件」、网盘或聊天应用，既保留对存放位置的决定权，
 * 又不用先选目录、再切到另一个应用去发送。
 */
@Composable
internal fun BackupRestoreDialog(
    memoryCount: Int,
    archiveCount: Int,
    knowledgeCount: Int,
    busy: Boolean,
    iconPack: IconPack,
    onExportMemory: () -> Unit,
    onImportMemory: () -> Unit,
    onRestoreArchive: () -> Unit,
    onClearArchive: () -> Unit,
    onExportKnowledge: () -> Unit,
    onImportKnowledge: () -> Unit,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_backup_title),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.action_close), onClick = onDismiss)
        },
    ) {
        // 内容比一屏高时要能滚：对话框统一把正文限高（见 PjmAeroDialog 的 CONTENT_MAX_HEIGHT），
        // 而这里没有 LazyColumn，不给滚动就会被**裁掉最后一项** ——
        // 实测「导入知识包」那行正好卡在弹窗底边上，点不到。
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(
                text = stringResource(R.string.ai_backup_memory_group),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.ai_backup_memory_count, memoryCount, archiveCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Tight),
            )
            SettingsButton(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_backup_export_memory),
                description = stringResource(R.string.ai_backup_export_memory_desc),
                onClick = onExportMemory,
            )
            SettingsButton(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_backup_import_memory),
                description = stringResource(R.string.ai_backup_import_memory_desc),
                onClick = onImportMemory,
            )
            // 冷库那一行：有内容才给「恢复 / 清空」，空的时候只说一句「还没有」
            if (archiveCount > 0) {
                SettingsButton(
                    icon = iconPack.actionRotate,
                    title = stringResource(R.string.ai_backup_archive_restore),
                    description = stringResource(R.string.ai_backup_archive_restore_desc),
                    onClick = onRestoreArchive,
                )
                SettingsButton(
                    icon = iconPack.actionDelete,
                    title = stringResource(R.string.ai_backup_archive_clear),
                    description = null,
                    onClick = onClearArchive,
                )
            } else {
                Text(
                    text = stringResource(R.string.ai_backup_archive_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }

            Spacer(Modifier.height(PjmSpacing.Normal))
            Text(
                text = stringResource(R.string.ai_backup_knowledge_group),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.ai_backup_knowledge_count, knowledgeCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Tight),
            )
            SettingsButton(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_backup_export_knowledge),
                description = stringResource(R.string.ai_backup_export_knowledge_desc),
                onClick = onExportKnowledge,
            )
            SettingsButton(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_backup_import_knowledge),
                description = stringResource(R.string.ai_backup_import_knowledge_desc),
                onClick = onImportKnowledge,
            )

            if (busy) {
                Spacer(Modifier.height(PjmSpacing.Small))
                Text(
                    text = stringResource(R.string.ai_backup_busy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
