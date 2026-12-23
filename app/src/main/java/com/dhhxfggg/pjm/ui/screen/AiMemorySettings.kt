package com.dhhxfggg.pjm.ui.screen

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ShareUtils
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel
import com.dhhxfggg.pjm.ui.viewmodel.PackageNotice

/**
 * 记忆与知识页。
 *
 * 旧版把长期记忆、待确认候选、记忆整理模型、知识库、语义检索、备份
 * 全部塞在一个分组里，一屏十几行。这里按「记忆 / 知识 / 备份」
 * 拆成三块，每块只回答一个问题。
 *
 * ### 为什么语义检索不在这里
 * 向量服务是**独立的服务配置**，不是记忆的一部分。它现在在 AI 首页的
 * 「向量服务」入口里，和对话模型并排但互不影响（见 [AiEmbeddingSettings]）。
 */
@Composable
internal fun AiMemorySettings(
    onOpenMemoryList: () -> Unit = {},
    onOpenKnowledgeList: () -> Unit = {},
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showCandidates by remember { mutableStateOf(false) }
    var showConsolidatePicker by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showArchiveClearConfirm by remember { mutableStateOf(false) }

    // 导入仍然用系统文件选择器：导出是分享出去，导入必须从用户指定的文件读。
    val memoryImporter =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.importMemory(uri)
        }
    val knowledgeImporter =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.importKnowledge(uri)
        }

    val shareTitle = stringResource(R.string.ai_backup_share_title)
    val shareNothing = stringResource(R.string.toast_share_nothing_available)
    // 在组合期取好前缀：LaunchedEffect 里不能用 LocalContext.getString，
    // 那不会跟随语言/配置变化（lint: LocalContextGetResourceValueCall）。
    val shareFailedPrefix = stringResource(R.string.ai_backup_share_failed, "")

    // 导出 = 生成文件 + 立刻打开系统分享。文件留在缓存里给接收方读，
    // 由 AiPackageIo 的 24 小时 TTL 回收，不能在这里删。
    LaunchedEffect(state.pendingShare) {
        val request = state.pendingShare ?: return@LaunchedEffect
        val chooser = ShareUtils.createShareChooser(context, request.file, shareTitle, request.mimeType)
        if (chooser == null) {
            AppNoticeBus.warning(title = shareNothing)
        } else {
            runCatching {
                context.startActivity(chooser.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            }.onFailure {
                PjmLogger.e("AiMemorySettings", "无法打开分享", it)
                AppNoticeBus.warning(
                    title = shareFailedPrefix + (it.message ?: it.javaClass.simpleName),
                )
            }
        }
        viewModel.clearPendingShare()
    }

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(
            text = stringResource(R.string.ai_page_memory_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.Small),
        )

        // ---- 长期记忆 ----
        SettingsCategory(title = stringResource(R.string.ai_memory_title)) {
            Text(
                text = stringResource(R.string.ai_memory_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            // 记忆与人格是两个独立的东西（用户的原话：「像插件一样互不影响」）。
            Text(
                text = stringResource(R.string.ai_memory_independent),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
            )
            SettingsSwitch(
                icon = iconPack.persona,
                title = stringResource(R.string.ai_memory_enable),
                description =
                    if (state.memorySettings.masterEnabled) {
                        stringResource(R.string.ai_memory_enable_desc_on)
                    } else {
                        stringResource(R.string.ai_memory_enable_desc_off)
                    },
                checked = state.memorySettings.masterEnabled,
                onCheckedChange = { viewModel.saveMemorySettings(state.memorySettings.copy(masterEnabled = it)) },
            )
            if (state.memorySettings.masterEnabled) {
                SettingsButton(
                    icon = iconPack.persona,
                    title = stringResource(R.string.ai_memory_profile),
                    description =
                        state.memoryBook.profile.ifBlank {
                            stringResource(R.string.ai_memory_profile_empty)
                        },
                    onClick = { showProfileDialog = true },
                )
                SettingsButton(
                    icon = iconPack.persona,
                    title = stringResource(R.string.ai_memory_manage),
                    description =
                        stringResource(
                            R.string.ai_memory_manage_desc,
                            state.memoryBook.entries.size,
                            state.memoryCandidates.size,
                        ),
                    onClick = onOpenMemoryList,
                )
                // 只有真的有候选时才出现。常驻一个「0 条」的入口，
                // 用户会以为功能坏了；而候选是偶发产生的，出现本身就有信息量。
                if (state.memoryCandidates.isNotEmpty()) {
                    SettingsButton(
                        icon = iconPack.actionListPlus,
                        title = stringResource(R.string.ai_memory_candidate_title),
                        description = stringResource(R.string.ai_memory_candidate_desc, state.memoryCandidates.size),
                        onClick = { showCandidates = true },
                    )
                }
                SettingsSwitch(
                    icon = iconPack.actionListPlus,
                    title = stringResource(R.string.ai_memory_consolidate),
                    description =
                        if (state.taskModels.consolidateEnabled) {
                            stringResource(R.string.ai_memory_consolidate_desc_on)
                        } else {
                            stringResource(R.string.ai_memory_consolidate_desc_off)
                        },
                    checked = state.taskModels.consolidateEnabled,
                    onCheckedChange = {
                        viewModel.saveTaskModels(state.taskModels.copy(consolidateEnabled = it))
                    },
                )
                if (state.taskModels.consolidateEnabled) {
                    val consolidateProfile =
                        state.profiles.firstOrNull { it.id == state.taskModels.consolidateProviderId }
                    val consolidateModel =
                        consolidateProfile?.models?.firstOrNull { it.id == state.taskModels.consolidateModelId }
                    SettingsButton(
                        icon = iconPack.setAi,
                        title = stringResource(R.string.ai_memory_consolidate_model),
                        description =
                            if (consolidateProfile != null && consolidateModel != null) {
                                consolidateProfile.displayName + " · " + consolidateModel.label
                            } else {
                                stringResource(R.string.ai_memory_consolidate_model_unset)
                            },
                        onClick = { showConsolidatePicker = true },
                    )
                }
            }
        }

        // ---- 知识库 ----
        if (state.memorySettings.masterEnabled) {
            SettingsCategory(title = stringResource(R.string.ai_memory_knowledge_group)) {
                SettingsSwitch(
                    icon = iconPack.actionSearch,
                    title = stringResource(R.string.ai_knowledge_enable),
                    description = stringResource(R.string.ai_knowledge_desc),
                    checked = state.memorySettings.knowledgeEnabled,
                    onCheckedChange = { viewModel.saveMemorySettings(state.memorySettings.copy(knowledgeEnabled = it)) },
                )
                SettingsButton(
                    icon = iconPack.actionSearch,
                    title = stringResource(R.string.ai_knowledge_manage),
                    description = stringResource(R.string.ai_knowledge_manage_desc, state.knowledgeDocs.size),
                    onClick = {
                        // 上一次导入的提示只属于那一次操作，进入列表时不重复出现
                        viewModel.clearKnowledgeImport()
                        onOpenKnowledgeList()
                    },
                )
            }
        }

        // ---- 备份与恢复 ----
        if (state.memorySettings.masterEnabled) {
            SettingsCategory(title = stringResource(R.string.ai_memory_backup_group)) {
                SettingsButton(
                    icon = iconPack.actionOpen,
                    title = stringResource(R.string.ai_backup_title),
                    description =
                        stringResource(
                            R.string.ai_memory_backup_desc,
                            state.memoryBook.entries.size,
                            state.archiveCount,
                        ),
                    onClick = { showBackup = true },
                )
            }
        }

        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }

    // ---- 待确认的记忆 ----
    if (showCandidates) {
        MemoryCandidateDialog(
            candidates = state.memoryCandidates,
            iconPack = iconPack,
            onApprove = viewModel::approveMemoryCandidate,
            onReject = viewModel::rejectMemoryCandidate,
            onDismiss = { showCandidates = false },
        )
    }

    if (showProfileDialog) {
        MemoryProfileDialog(
            current = state.memoryBook.profile,
            onSave = {
                viewModel.saveMemoryProfile(it)
                showProfileDialog = false
            },
            onDismiss = { showProfileDialog = false },
        )
    }

    // ---- 选记忆整理模型 ----
    if (showConsolidatePicker) {
        TaskModelPickerDialog(
            title = stringResource(R.string.ai_memory_consolidate_pick_title),
            description = stringResource(R.string.ai_memory_consolidate_pick_desc),
            emptyText = stringResource(R.string.ai_memory_consolidate_pick_empty),
            profiles = state.profiles,
            iconPack = iconPack,
            onPick = { profile, modelId ->
                showConsolidatePicker = false
                viewModel.saveTaskModels(
                    state.taskModels.copy(
                        consolidateProviderId = profile.id,
                        consolidateModelId = modelId,
                    ),
                )
            },
            onDismiss = { showConsolidatePicker = false },
        )
    }

    // ---- 备份与恢复 ----
    if (showBackup) {
        BackupRestoreDialog(
            memoryCount = state.memoryBook.entries.size,
            archiveCount = state.archiveCount,
            knowledgeCount = state.knowledgeDocs.size,
            busy = state.packageBusy,
            iconPack = iconPack,
            onExportMemory = viewModel::exportMemory,
            onImportMemory = { memoryImporter.launch(arrayOf("application/json", "text/*", "application/octet-stream")) },
            onRestoreArchive = viewModel::restoreArchive,
            onClearArchive = { showArchiveClearConfirm = true },
            onExportKnowledge = viewModel::exportKnowledge,
            onImportKnowledge = { knowledgeImporter.launch(arrayOf("application/json", "text/*", "application/octet-stream")) },
            onDismiss = { showBackup = false },
        )
    }

    // 清空冷库：不可逆，先二次确认
    if (showArchiveClearConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showArchiveClearConfirm = false },
            title = stringResource(R.string.ai_backup_archive_clear),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.ai_backup_archive_clear_confirm),
                    onClick = {
                        showArchiveClearConfirm = false
                        viewModel.clearArchive()
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showArchiveClearConfirm = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.ai_backup_archive_clear_desc, state.archiveCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }

    // 导入确认：包里有几条、会合并进现有几条，先说清楚再动手
    state.pendingMemoryImport?.let { pending ->
        PjmAeroDialog(
            onDismissRequest = viewModel::cancelMemoryImport,
            title = stringResource(R.string.ai_backup_import_memory),
            confirmButton = {
                PrimaryActionButton(
                    text = stringResource(R.string.ai_backup_import_confirm),
                    onClick = viewModel::confirmMemoryImport,
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = viewModel::cancelMemoryImport,
                )
            },
        ) {
            Text(
                text =
                    stringResource(
                        R.string.ai_backup_import_memory_desc_confirm,
                        pending.book.entries.size,
                        pending.archive.size,
                        state.memoryBook.entries.size,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }

    state.pendingKnowledgeImport?.let { pending ->
        PjmAeroDialog(
            onDismissRequest = viewModel::cancelKnowledgeImport,
            title = stringResource(R.string.ai_backup_import_knowledge),
            confirmButton = {
                PrimaryActionButton(
                    text = stringResource(R.string.ai_backup_import_confirm),
                    onClick = viewModel::confirmKnowledgeImport,
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = viewModel::cancelKnowledgeImport,
                )
            },
        ) {
            Text(
                text =
                    stringResource(
                        R.string.ai_backup_import_knowledge_desc_confirm,
                        pending.size,
                        pending.sumOf { it.text.length },
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }

    // 导入 / 导出的结果：一次性提示，显示过就清掉
    state.packageNotice?.let { notice ->
        val message = packageNoticeText(notice)
        LaunchedEffect(notice) {
            AppNoticeBus.info(title = message)
            viewModel.clearPackageNotice()
        }
    }
}

/**
 * 导入 / 导出结果的一句话。
 *
 * 放在界面层而不是 VM：文案要跟着语言走，而 VM 不该持有 R.string。
 */
@Composable
private fun packageNoticeText(notice: PackageNotice): String =
    when (notice.kind) {
        PackageNotice.Kind.EXPORT_EMPTY -> stringResource(R.string.ai_backup_export_empty)
        PackageNotice.Kind.EXPORT_FAILED ->
            stringResource(R.string.ai_backup_export_failed, notice.failure?.let { packageFailureText(it) } ?: notice.arg.orEmpty())
        PackageNotice.Kind.IMPORT_INVALID -> stringResource(R.string.ai_backup_import_invalid)
        PackageNotice.Kind.IMPORT_FAILED ->
            stringResource(R.string.ai_backup_import_failed, notice.failure?.let { packageFailureText(it) } ?: notice.arg.orEmpty())
        PackageNotice.Kind.IMPORT_DONE -> stringResource(R.string.ai_backup_import_done, notice.arg.orEmpty())
        PackageNotice.Kind.ARCHIVE_EMPTY -> stringResource(R.string.ai_backup_archive_empty)
        PackageNotice.Kind.ARCHIVE_RESTORED -> stringResource(R.string.ai_backup_archive_restored, notice.arg.orEmpty())
        PackageNotice.Kind.ARCHIVE_RESTORE_FAILED ->
            stringResource(R.string.ai_backup_archive_restore_failed, notice.arg.orEmpty())
        PackageNotice.Kind.ARCHIVE_CLEARED -> stringResource(R.string.ai_backup_archive_cleared)
    }

/**
 * 用户画像的编辑弹窗。
 *
 * 画像只有一段话，不值得单独一页；但它与「很多条的列表」是两件事，
 * 所以入口放在记忆设置页，而不是塞进列表头部。
 */
@Composable
private fun MemoryProfileDialog(
    current: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var profile by remember(current) { mutableStateOf(current) }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_memory_profile),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_save),
                onClick = { onSave(profile.trim()) },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        PjmTextField(
            value = profile,
            onValueChange = { profile = it.take(MemoryBook.MAX_PROFILE_CHARS) },
            label = stringResource(R.string.ai_memory_profile),
            placeholder = stringResource(R.string.ai_memory_profile_hint),
            singleLine = false,
            minLines = 2,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
