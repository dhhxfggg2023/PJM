package com.dhhxfggg.pjm.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingIndex
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmSegmented
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetSage
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel
import com.dhhxfggg.pjm.ui.viewmodel.PackageNotice
import com.dhhxfggg.pjm.ui.viewmodel.PermissionScope

/**
 * AI 助手设置页 —— **总线页**，不是编辑页。
 *
 * ### 三个入口，三个所有者
 *  - **模型服务** → [com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersScreen]（多份档案，各自有地址/模型/Key）
 *  - **人格**     → [AiPersonasScreen]（多份人格，各自有风格/硬规则）
 *  - 授权范围     → 本页直接管（只有两个开关，不值得单独一页）
 *
 * ### 为什么模型与人格都不在本页编辑
 * 两者都是**多条目**的：模型服务有 N 份档案，人格有 N 份。
 * 硬塞进本页会得到一个很长的表单 —— 地址、模型、Key 各要多份输入框，
 * 人格还要再来一份多行文本，加起来十几行，而用户根本分不清
 * 「哪一组是当前生效的」。独立成二级页面后，本页每一行只回答一个问题：
 * **现在生效的是什么**。
 *
 * ### 对话记录留在本页
 * 它是「清除全部」这一件不可逆操作，必须带二次确认，
 * 和授权范围一样属于「中枢」而不属于某个多条目集合。
 */
@Composable
internal fun AiSettings(
    onOpenProviders: () -> Unit = {},
    onOpenPersonas: () -> Unit = {},
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showClearHistory by remember { mutableStateOf(false) }
    var showSearchPicker by remember { mutableStateOf(false) }
    var showSearchKey by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showMemoryDialog by remember { mutableStateOf(false) }
    var showKnowledgeDialog by remember { mutableStateOf(false) }
    var showToolCatalog by remember { mutableStateOf(false) }
    var showDigestPicker by remember { mutableStateOf(false) }
    var showConsolidatePicker by remember { mutableStateOf(false) }
    var showEmbeddingPicker by remember { mutableStateOf(false) }
    var showMoodPicker by remember { mutableStateOf(false) }
    var showCandidates by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showArchiveClearConfirm by remember { mutableStateOf(false) }

    // 文件导入走系统选择器。放在这里而不是弹窗里：
    // 选择器是另一个界面，弹窗会退到它后面；权限与结果都归 Activity 管。
    val knowledgeFilePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            // 取消选择时 uri 为 null：什么都不做，弹窗还开着
            if (uri != null) viewModel.importKnowledgeFile(uri)
        }

    // 记忆包 / 知识包的进出。四个启动器分开写而不是复用一个：
    // CreateDocument 只在启动时才知道建议文件名，混用会让「导出记忆」存成 knowledge.json。
    val memoryExporter =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) viewModel.exportMemory(uri)
        }
    val memoryImporter =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.importMemory(uri)
        }
    val knowledgeExporter =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) viewModel.exportKnowledge(uri)
        }
    val knowledgeImporter =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.importKnowledge(uri)
        }

    // 回调里要用到的文案在组合期先取好：
    // stringResource 只能在组合期调用，而保存结果是**回调**里才知道的。
    val historyClearedMsg = stringResource(R.string.ai_clear_history_done)
    val resetDoneMsg = stringResource(R.string.ai_perm_reset_done)
    val sessionCount = state.sessionCount
    val defaultPersona = state.defaultPersona

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        // ---- 模型服务 ----
        SettingsCategory(title = stringResource(R.string.ai_providers_title)) {
            SettingsButton(
                icon = iconPack.setAi,
                title = stringResource(R.string.ai_providers_manage),
                description = state.providerSummary ?: stringResource(R.string.ai_providers_manage_desc),
                onClick = onOpenProviders,
            )
        }

        // ---- 人格 ----
        SettingsCategory(title = stringResource(R.string.ai_personas_title)) {
            SettingsButton(
                icon = iconPack.persona,
                title = stringResource(R.string.ai_personas_manage),
                // 说明写「当前默认是哪份 + 总共几份」：
                // 只写「管理人格」的话，用户看不出自己现在用的是哪一份。
                description =
                    stringResource(
                        R.string.ai_personas_manage_desc,
                        defaultPersona.name.ifBlank { stringResource(R.string.ai_personas_untitled) },
                        state.personaBook.personas.size,
                    ),
                onClick = onOpenPersonas,
                accent = PresetLavender,
            )
        }

        // ---- 长期记忆 ----
        //
        // 主开关默认关：关着时 ChatService 完全不读记忆库（见 memoryBlockOf），
        // 请求与普通聊天逐字节一致。子项只在主开关打开后出现，
        // 避免「开了子开关但主闸没开」的困惑。
        SettingsCategory(title = stringResource(R.string.ai_memory_title)) {
            Text(
                text = stringResource(R.string.ai_memory_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            // 记忆与人格是两个独立的东西（用户的原话：「像插件一样互不影响」）。
            // 这行不是装饰：在此之前，用户只能从「换了人格记忆还在」这件事上猜。
            Text(
                text = stringResource(R.string.ai_memory_independent),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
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
                    title = stringResource(R.string.ai_memory_manage),
                    description =
                        stringResource(
                            R.string.ai_memory_manage_desc,
                            state.memoryBook.entries.size,
                            state.memoryCandidates.size,
                        ),
                    onClick = { showMemoryDialog = true },
                    accent = PresetLavender,
                )
                // 只有真的有候选时才出现。常驻一个「0 条」的入口，
                // 用户会以为功能坏了；而候选是偶发产生的，出现本身就有信息量。
                if (state.memoryCandidates.isNotEmpty()) {
                    SettingsButton(
                        icon = iconPack.actionListPlus,
                        title = stringResource(R.string.ai_memory_candidate_title),
                        description = stringResource(R.string.ai_memory_candidate_desc, state.memoryCandidates.size),
                        onClick = { showCandidates = true },
                        accent = PresetSage,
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
                        accent = PresetLavender,
                    )
                }
                SettingsButton(
                    icon = iconPack.actionOpen,
                    title = stringResource(R.string.ai_backup_title),
                    description =
                        stringResource(
                            R.string.ai_backup_row_desc,
                            state.memoryBook.entries.size,
                            state.archiveCount,
                        ),
                    onClick = { showBackup = true },
                )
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
                        // 上一次导入的提示只属于那一次操作，重新打开弹窗时不重复出现
                        viewModel.clearKnowledgeImport()
                        showKnowledgeDialog = true
                    },
                    accent = PresetSage,
                )
                // 语义检索：影响记忆与知识两条召回路径，所以放在它们后面，
                // 而不是塞进知识库——用户会以为它只对知识库生效。
                SettingsSwitch(
                    icon = iconPack.actionSearch,
                    title = stringResource(R.string.ai_embedding_title),
                    description =
                        if (state.embeddingSettings.enabled) {
                            stringResource(R.string.ai_embedding_enable_desc_on)
                        } else {
                            stringResource(R.string.ai_embedding_enable_desc_off)
                        },
                    checked = state.embeddingSettings.enabled,
                    onCheckedChange = {
                        viewModel.saveEmbeddingSettings(state.embeddingSettings.copy(enabled = it))
                    },
                )
                if (state.embeddingSettings.enabled) {
                    val embeddingProfile =
                        state.profiles.firstOrNull { it.id == state.embeddingSettings.providerId }
                    val embeddingModel =
                        embeddingProfile?.models?.firstOrNull { it.id == state.embeddingSettings.modelId }
                    SettingsButton(
                        icon = iconPack.setAi,
                        title = stringResource(R.string.ai_embedding_model),
                        description =
                            if (embeddingProfile != null && embeddingModel != null) {
                                embeddingProfile.displayName + " · " + embeddingModel.label
                            } else {
                                stringResource(R.string.ai_embedding_model_unset)
                            },
                        onClick = { showEmbeddingPicker = true },
                        accent = PresetLavender,
                    )
                    // 隐私代价必须写在开关旁边，而不是藏进帮助页：
                    // 打开它就意味着原文会离开这台设备。
                    Text(
                        text = stringResource(R.string.ai_embedding_privacy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    state.semanticStatus?.let { status ->
                        if (status.tooLarge) {
                            Text(
                                text =
                                    stringResource(
                                        R.string.ai_embedding_too_large,
                                        status.total,
                                        EmbeddingIndex.MAX_ENTRIES,
                                    ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            )
                        } else {
                            Text(
                                text =
                                    if (status.total == 0) {
                                        stringResource(R.string.ai_embedding_empty)
                                    } else {
                                        stringResource(R.string.ai_embedding_status, status.indexed, status.total)
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            )
                            if (status.total > 0 && !status.complete) {
                                Text(
                                    text = stringResource(R.string.ai_embedding_status_partial),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    SettingsButton(
                        icon = iconPack.actionRotate,
                        title = stringResource(R.string.ai_embedding_build),
                        description =
                            if (state.semanticBusy) {
                                val progress = state.semanticProgress
                                if (progress != null) {
                                    stringResource(R.string.ai_embedding_building, progress.first, progress.second)
                                } else {
                                    stringResource(R.string.ai_embedding_building, 0, 0)
                                }
                            } else {
                                stringResource(R.string.ai_embedding_build_desc)
                            },
                        onClick = viewModel::buildSemanticIndex,
                        accent = PresetSage,
                    )
                    state.semanticError?.let { message ->
                        Text(
                            text = stringResource(R.string.ai_embedding_build_failed, message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                    state.semanticAdded?.let { added ->
                        Text(
                            text =
                                if (added == 0) {
                                    stringResource(R.string.ai_embedding_build_latest)
                                } else {
                                    stringResource(R.string.ai_embedding_build_done, added)
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        // ---- 长对话摘要 ----
        //
        // 默认关，而且必须**先选模型**才会真的跑。两条限制是同一个理由：
        // 这个功能在用户看不见的地方发请求，那就不能有「装完自己就开始花钱」的默认。
        // 与长期记忆分开一组：记忆是「它记得什么」，摘要是「它怎么压缩历史」，
        // 混在一起会让用户以为关掉记忆就不会再花钱。
        SettingsCategory(title = stringResource(R.string.ai_digest_title)) {
            Text(
                text = stringResource(R.string.ai_digest_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            SettingsSwitch(
                icon = iconPack.actionRotate,
                title = stringResource(R.string.ai_digest_enable),
                description =
                    if (state.taskModels.digestEnabled) {
                        stringResource(R.string.ai_digest_enable_desc_on)
                    } else {
                        stringResource(R.string.ai_digest_enable_desc_off)
                    },
                checked = state.taskModels.digestEnabled,
                onCheckedChange = { viewModel.saveTaskModels(state.taskModels.copy(digestEnabled = it)) },
            )
            if (state.taskModels.digestEnabled) {
                val digestProfile = state.profiles.firstOrNull { it.id == state.taskModels.digestProviderId }
                val digestModel = digestProfile?.models?.firstOrNull { it.id == state.taskModels.digestModelId }
                SettingsButton(
                    icon = iconPack.setAi,
                    title = stringResource(R.string.ai_digest_model),
                    description =
                        if (digestProfile != null && digestModel != null) {
                            digestProfile.displayName + " · " + digestModel.label
                        } else {
                            stringResource(R.string.ai_digest_model_unset)
                        },
                    onClick = { showDigestPicker = true },
                    accent = PresetLavender,
                )
                if (state.digestCount > 0) {
                    Text(
                        text = stringResource(R.string.ai_digest_count, state.digestCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // ---- 心情识别 ----
        //
        // 它也是「在用户看不见的地方发请求」，所以同样是默认关 + 手动选模型。
        // 但与摘要不同，它必须在**发送前**跑完：判断结果要影响这一条回答的语气。
        SettingsCategory(title = stringResource(R.string.ai_mood_title)) {
            Text(
                text = stringResource(R.string.ai_mood_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            SettingsSwitch(
                icon = iconPack.stateSparkle,
                title = stringResource(R.string.ai_mood_enable),
                description =
                    if (state.taskModels.moodEnabled) {
                        stringResource(R.string.ai_mood_enable_desc_on)
                    } else {
                        stringResource(R.string.ai_mood_enable_desc_off)
                    },
                checked = state.taskModels.moodEnabled,
                onCheckedChange = { viewModel.saveTaskModels(state.taskModels.copy(moodEnabled = it)) },
            )
            if (state.taskModels.moodEnabled) {
                val moodProfile = state.profiles.firstOrNull { it.id == state.taskModels.moodProviderId }
                val moodModel = moodProfile?.models?.firstOrNull { it.id == state.taskModels.moodModelId }
                SettingsButton(
                    icon = iconPack.setAi,
                    title = stringResource(R.string.ai_mood_model),
                    description =
                        if (moodProfile != null && moodModel != null) {
                            moodProfile.displayName + " · " + moodModel.label
                        } else {
                            stringResource(R.string.ai_mood_model_unset)
                        },
                    onClick = { showMoodPicker = true },
                    accent = PresetLavender,
                )
                Text(
                    text = stringResource(R.string.ai_mood_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        // ---- 联网搜索 ----
        //
        // 单独成组而不是并进「授权范围」：授权范围那一组管的是「准不准」，
        // 而这里管的是「用哪家、Key 填什么」—— 一个是开关，一个是配置。
        // 混在一起用户会以为填了 Key 就等于授权了。
        SettingsCategory(title = stringResource(R.string.ai_search_group)) {
            Text(
                text = stringResource(R.string.ai_search_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            SettingsSwitch(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_search_enable),
                description =
                    when {
                        state.searchSettings.provider == null -> stringResource(R.string.ai_search_need_provider)
                        // DeepSeek 不需要单独 Key：无论开关开没开，都别提示「还差一个 Key」
                        state.searchSettings.provider?.needsKey == false -> stringResource(R.string.ai_search_use_chat_key)
                        state.searchSettings.isUsable -> stringResource(R.string.ai_search_ready)
                        else -> stringResource(R.string.ai_search_need_key)
                    },
                checked = state.searchSettings.enabled,
                onCheckedChange = { viewModel.saveSearch(state.searchSettings.copy(enabled = it)) },
            )
            SettingsButton(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_search_provider),
                description =
                    state.searchSettings.provider?.title
                        ?: stringResource(R.string.ai_search_not_configured),
                onClick = { showSearchPicker = true },
            )
            // Key 那一行只在「这家真的需要单独 Key」时才有意义：
            // DeepSeek 与对话服务共用一个 Key，再让用户填一遍只会填错。
            state.searchSettings.provider?.let { provider ->
                if (provider.needsKey) {
                    SettingsButton(
                        icon = iconPack.actionOpen,
                        title = stringResource(R.string.ai_search_key_title),
                        description =
                            if (state.searchSettings.apiKey.isNullOrBlank()) {
                                stringResource(R.string.ai_search_key_unset)
                            } else {
                                stringResource(R.string.ai_search_key_set)
                            },
                        onClick = { showSearchKey = true },
                    )
                } else {
                    Text(
                        text = stringResource(R.string.ai_search_deepseek_reuse),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // ---- 授权范围 ----
        //
        // 四个能力域 × 三档，一个域一行。
        //
        // ### 为什么不是一排开关
        // 上一版是「四个允许开关 + 三个要问一次开关」：同一个能力域要靠两个开关的
        // 组合才能表达出三种状态，其中还有一格（允许=关、要问=开）根本没有意义。
        // 用户看到七行开关时，无法回答「AI 现在到底能不能删我的文件」。
        // 三档分段控件把「一个域的三种可能状态」画成一个控件，一眼可读。
        //
        // ### 默认全关
        // 新装应用时四档都是「拒绝」：不主动打开，AI 连列清单都做不了。
        // 每一行的说明同时写清「开着会怎样」和「关掉会怎样」——
        // 只说一半的开关，用户只能靠试。
        SettingsCategory(title = stringResource(R.string.ai_group_permission)) {
            Text(
                text = stringResource(R.string.ai_perm_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            PermissionRow(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_perm_read_title),
                description = stringResource(R.string.ai_perm_read_desc),
                access = state.policy.read,
                onSelect = { viewModel.setAccess(PermissionScope.Read, it) },
            )
            PermissionRow(
                icon = iconPack.actionRename,
                title = stringResource(R.string.ai_perm_modify_title),
                description = stringResource(R.string.ai_perm_modify_desc),
                access = state.policy.modify,
                onSelect = { viewModel.setAccess(PermissionScope.Modify, it) },
            )
            PermissionRow(
                icon = iconPack.actionDelete,
                title = stringResource(R.string.ai_perm_delete_title),
                description = stringResource(R.string.ai_perm_delete_desc),
                access = state.policy.delete,
                // 删除不给「允许」：不可逆的操作永远逐次确认
                options = listOf(ASK_LABEL, DENY_LABEL),
                onSelect = { access -> viewModel.setAccess(PermissionScope.Delete, access) },
                dangerLast = true,
            )
            PermissionRow(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_perm_search_title),
                description = stringResource(R.string.ai_perm_search_desc),
                access = state.policy.search,
                onSelect = { viewModel.setAccess(PermissionScope.Search, it) },
            )
            // 外发（SEND_OUT）原来这里有一行「恒为拒绝」的说明。
            // 删掉的理由：它是**没有一个工具会声明**的能力域，摆在这里等于让用户去读
            // 一条永远不可能发生的规则；「AI 不能把文件发出去」这句结论已经写进上面
            // 的 ai_perm_intro，那里才是它该出现的地方（讲适用范围，而不是伪装成一个设置）。
            // 闸门本身没动：AgentPolicy 里 SEND_OUT 仍然恒为 Deny，将来真有工具声明它，
            // 它也照样被拒 —— 去掉的只是这行说明，不是那道闸。
            // 工具清单：把「四档授权」底下到底有哪些能力摊开。
            // 它放在授权范围这一组里而不是单独一组，因为用户带着
            // 「这个开关到底管了什么」的疑问来到这里。
            SettingsButton(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_tool_catalog),
                description =
                    if (state.disabledTools.isEmpty()) {
                        stringResource(R.string.ai_tool_catalog_desc, state.tools.size)
                    } else {
                        stringResource(R.string.ai_tool_catalog_desc_count, state.tools.size, state.disabledTools.size)
                    },
                onClick = { showToolCatalog = true },
            )
            SettingsButton(
                icon = iconPack.actionRotate,
                title = stringResource(R.string.ai_perm_reset),
                description = stringResource(R.string.ai_perm_reset_desc),
                onClick = { showResetConfirm = true },
            )
        }

        // ---- 对话记录 ----
        SettingsCategory(title = stringResource(R.string.ai_group_history)) {
            SettingsButton(
                icon = iconPack.actionDelete,
                title = stringResource(R.string.ai_action_clear_history),
                description =
                    if (sessionCount > 0) {
                        stringResource(R.string.ai_session_count, sessionCount) +
                            " · " +
                            stringResource(R.string.ai_desc_history)
                    } else {
                        stringResource(R.string.ai_no_session)
                    },
                onClick = { showClearHistory = true },
            )
        }

        Spacer(Modifier.height(24.dp))
        SettingsBottomSpacer()
    }

    // ---- 选搜索服务：两家都是「既能搜又能读正文」的，理由见 SearchProvider 的注释 ----
    if (showSearchPicker) {
        PjmAeroDialog(
            onDismissRequest = { showSearchPicker = false },
            title = stringResource(R.string.ai_search_pick_provider),
            confirmButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showSearchPicker = false },
                )
            },
        ) {
            Column {
                SearchProvider.entries.forEach { provider ->
                    SettingsButton(
                        icon = iconPack.actionSearch,
                        title = provider.title,
                        description = null,
                        onClick = {
                            showSearchPicker = false
                            // 换服务时把旧 Key 一起清掉：两家平台的 Key 不通用，
                            // 留着只会让新服务一直 401，而用户以为自己填过了。
                            viewModel.saveSearch(
                                state.searchSettings.copy(providerId = provider.id, apiKey = null),
                            )
                        },
                    )
                }
            }
        }
    }

    // ---- 搜索服务 Key ----
    if (showSearchKey) {
        val provider = state.searchSettings.provider
        SearchKeyDialog(
            provider = provider,
            hasKey = !state.searchSettings.apiKey.isNullOrBlank(),
            onSave = { key ->
                showSearchKey = false
                viewModel.saveSearch(state.searchSettings.copy(apiKey = key))
            },
            onClear = {
                showSearchKey = false
                viewModel.saveSearch(state.searchSettings.copy(apiKey = null))
            },
            onDismiss = { showSearchKey = false },
        )
    }

    // ---- 清除对话记录：不可逆，先二次确认 ----
    if (showClearHistory) {
        PjmAeroDialog(
            onDismissRequest = { showClearHistory = false },
            title = stringResource(R.string.ai_clear_history_confirm_title),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.ai_clear_history_confirm),
                    onClick = {
                        showClearHistory = false
                        viewModel.clearHistory {
                            AppNoticeBus.info(title = historyClearedMsg)
                        }
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showClearHistory = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.ai_clear_history_confirm_desc, sessionCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }

    // ---- 长期记忆：管理弹窗 ----
    if (showMemoryDialog) {
        MemoryManageDialog(
            book = state.memoryBook,
            iconPack = iconPack,
            onAdd = viewModel::addMemory,
            onDelete = viewModel::deleteMemory,
            onTogglePin = { id, pinned -> viewModel.toggleMemoryPin(id, pinned) },
            onSaveProfile = viewModel::saveMemoryProfile,
            onDismiss = { showMemoryDialog = false },
        )
    }

    // ---- 知识库：管理弹窗 ----
    if (showKnowledgeDialog) {
        KnowledgeManageDialog(
            docs = state.knowledgeDocs,
            busy = state.knowledgeImportBusy,
            result = state.knowledgeImportResult,
            iconPack = iconPack,
            onAdd = viewModel::addKnowledge,
            onImportFile = { knowledgeFilePicker.launch(KNOWLEDGE_MIME_TYPES) },
            onImportUrl = viewModel::importKnowledgeUrl,
            onDelete = viewModel::deleteKnowledge,
            onToggleEnabled = { id, enabled -> viewModel.toggleKnowledge(id, enabled) },
            onDismiss = { showKnowledgeDialog = false },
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
            // 建议文件名带日期：同一个目录里备份两次不会互相覆盖
            onExportMemory = { memoryExporter.launch("pjm-memory-" + fileStamp() + ".json") },
            onImportMemory = { memoryImporter.launch(arrayOf("application/json", "text/*", "application/octet-stream")) },
            onRestoreArchive = viewModel::restoreArchive,
            onClearArchive = { showArchiveClearConfirm = true },
            onExportKnowledge = { knowledgeExporter.launch("pjm-knowledge-" + fileStamp() + ".json") },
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

    // ---- 选摘要模型 ----
    //
    // 平铺成「档案 · 模型」而不是两级菜单：摘要只需要选**一个**模型，
    // 两级菜单多一次点击，而可选组合本来就不多。
    if (showDigestPicker) {
        TaskModelPickerDialog(
            title = stringResource(R.string.ai_digest_pick_title),
            description = stringResource(R.string.ai_digest_pick_desc),
            emptyText = stringResource(R.string.ai_digest_pick_empty),
            profiles = state.profiles,
            iconPack = iconPack,
            onPick = { profile, modelId ->
                showDigestPicker = false
                viewModel.saveTaskModels(
                    state.taskModels.copy(
                        digestProviderId = profile.id,
                        digestModelId = modelId,
                    ),
                )
            },
            onDismiss = { showDigestPicker = false },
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

    // ---- 选向量模型 ----
    if (showEmbeddingPicker) {
        TaskModelPickerDialog(
            title = stringResource(R.string.ai_embedding_pick_title),
            description = stringResource(R.string.ai_embedding_pick_desc),
            emptyText = stringResource(R.string.ai_embedding_pick_empty),
            profiles = state.profiles,
            iconPack = iconPack,
            onPick = { profile, modelId ->
                showEmbeddingPicker = false
                viewModel.saveEmbeddingSettings(
                    state.embeddingSettings.copy(
                        providerId = profile.id,
                        modelId = modelId,
                    ),
                )
            },
            onDismiss = { showEmbeddingPicker = false },
        )
    }

    // ---- 选心情判断模型 ----
    if (showMoodPicker) {
        TaskModelPickerDialog(
            title = stringResource(R.string.ai_mood_pick_title),
            description = stringResource(R.string.ai_mood_pick_desc),
            emptyText = stringResource(R.string.ai_mood_pick_empty),
            profiles = state.profiles,
            iconPack = iconPack,
            onPick = { profile, modelId ->
                showMoodPicker = false
                viewModel.saveTaskModels(
                    state.taskModels.copy(
                        moodProviderId = profile.id,
                        moodModelId = modelId,
                    ),
                )
            },
            onDismiss = { showMoodPicker = false },
        )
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

    // ---- 工具清单 ----
    if (showToolCatalog) {
        ToolCatalogDialog(
            tools = state.tools,
            policy = state.policy,
            onToggle = viewModel::setToolEnabled,
            onEnableAll = viewModel::enableAllTools,
            onDismiss = { showToolCatalog = false },
        )
    }

    // ---- 恢复默认授权：一次改掉四档，也要二次确认 ----
    //
    // 它不像「清除对话记录」那样删数据，所以确认按钮不用危险色；
    // 但它会**一次改掉四项**，而用户点进来通常只想着改其中一项 ——
    // 没有确认的话，误触一次就得把四档重新调回来，而且没有任何撤销入口。
    if (showResetConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showResetConfirm = false },
            title = stringResource(R.string.ai_perm_reset),
            confirmButton = {
                PrimaryActionButton(
                    text = stringResource(R.string.ai_perm_reset_confirm),
                    onClick = {
                        showResetConfirm = false
                        viewModel.resetPolicy()
                        AppNoticeBus.info(title = resetDoneMsg)
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showResetConfirm = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.ai_perm_reset_confirm_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * 一档授权：标题 + 说明 + 三档分段控件。
 *
 * 说明文字分两行写：「允许时会发生什么」「拒绝时会发生什么」。
 * 只写一面的开关，用户只能靠试才知道关掉之后是什么样。
 */
@Composable
private fun PermissionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    access: AgentPolicy.Access,
    onSelect: (AgentPolicy.Access) -> Unit,
    options: List<String> = listOf(ALLOW_LABEL, ASK_LABEL, DENY_LABEL),
    dangerLast: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier =
                    Modifier
                        .size(PjmSpacing.IconBox)
                        .clip(AppShapes.iconBox)
                        .background(scheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(PjmIconSize.Card),
                )
            }
            Spacer(Modifier.width(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        val index =
            when {
                // 删除那一档只有两项：允许/询问/拒绝里它在 options 里是「每次询问 / 拒绝」
                options.size == 2 -> if (access == AgentPolicy.Access.Deny) 1 else 0
                access == AgentPolicy.Access.Allow -> 0
                access == AgentPolicy.Access.Ask -> 1
                else -> 2
            }
        PjmSegmented(
            options = options,
            selectedIndex = index,
            // 删除那一档不让选「允许」：这里把它映射回两个合法值
            onSelect = { picked ->
                if (options.size == 2) {
                    onSelect(if (picked == 1) AgentPolicy.Access.Deny else AgentPolicy.Access.Ask)
                } else {
                    onSelect(
                        when (picked) {
                            0 -> AgentPolicy.Access.Allow
                            1 -> AgentPolicy.Access.Ask
                            else -> AgentPolicy.Access.Deny
                        },
                    )
                }
            },
            dangerIndex = if (dangerLast) options.lastIndex else null,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

/**
 * 选一个「后台任务用的模型」。
 *
 * 摘要与记忆整理共用这一份：两处都只需要从「档案 · 模型」里挑一个，
 * 各写一遍的话，迟早一处支持停用的档案、另一处忘掉。
 */
@Composable
private fun TaskModelPickerDialog(
    title: String,
    description: String,
    emptyText: String,
    profiles: List<AiProviderProfile>,
    iconPack: IconPack,
    onPick: (AiProviderProfile, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val choices =
        profiles
            .filter { it.enabled && it.isComplete }
            .flatMap { profile -> profile.models.map { profile to it } }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            if (choices.isEmpty()) {
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(choices.size) { index ->
                        val (profile, model) = choices[index]
                        SettingsButton(
                            icon = iconPack.setAi,
                            title = model.label,
                            description = profile.displayName + " · " + model.id,
                            onClick = { onPick(profile, model.id) },
                        )
                    }
                }
            }
        }
    }
}

/** 导出文件名的日期戳（分钟精度够用，同一分钟内二次导出会由系统问是否覆盖） */
private fun fileStamp(): String {
    val format = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
    return format.format(java.util.Date())
}

/**
 * 导入 / 导出结果的一句话。
 *
 * 放在界面层而不是 VM：文案要跟着语言走，而 VM 不该持有 R.string。
 */
@Composable
private fun packageNoticeText(notice: PackageNotice): String =
    when (notice.kind) {
        PackageNotice.Kind.EXPORT_OK -> stringResource(R.string.ai_backup_export_ok)
        PackageNotice.Kind.EXPORT_EMPTY -> stringResource(R.string.ai_backup_export_empty)
        PackageNotice.Kind.EXPORT_FAILED -> stringResource(R.string.ai_backup_export_failed, notice.arg.orEmpty())
        PackageNotice.Kind.IMPORT_INVALID -> stringResource(R.string.ai_backup_import_invalid)
        PackageNotice.Kind.IMPORT_FAILED -> stringResource(R.string.ai_backup_import_failed, notice.arg.orEmpty())
        PackageNotice.Kind.IMPORT_DONE -> stringResource(R.string.ai_backup_import_done, notice.arg.orEmpty())
        PackageNotice.Kind.ARCHIVE_EMPTY -> stringResource(R.string.ai_backup_archive_empty)
        PackageNotice.Kind.ARCHIVE_RESTORED -> stringResource(R.string.ai_backup_archive_restored, notice.arg.orEmpty())
        PackageNotice.Kind.ARCHIVE_CLEARED -> stringResource(R.string.ai_backup_archive_cleared)
    }

/** 三档的文案：与授权页、提议卡共用同一套说法，避免两处各叫一个名字 */
private val ALLOW_LABEL = "允许"
private val ASK_LABEL = "每次询问"
private val DENY_LABEL = "拒绝"

/**
 * 搜索服务 Key 的输入弹窗。
 *
 * ### 为什么不复用模型 Key 的那个弹窗
 * 两者字段一样，但**说明文字必须不同**：模型 Key 那个讲的是「这份档案的凭据」，
 * 而这里最容易犯的错是把**对话模型的 Key** 填进来 —— 两个平台、两个账号，
 * 填错了只会一直无权限，而错误信息完全指不到这一层。
 */
@Composable
private fun SearchKeyDialog(
    provider: SearchProvider?,
    hasKey: Boolean,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var key by remember { mutableStateOf("") }
    val context = LocalContext.current
    val cannotOpenMsg = stringResource(R.string.ai_providers_cannot_open_browser)

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_search_key_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_action_save_api_key),
                enabled = key.isNotBlank(),
                onClick = { onSave(key.trim()) },
            )
        },
        dismissButton = {
            if (hasKey) {
                TextActionButton(
                    text = stringResource(R.string.ai_action_clear_api_key),
                    onClick = onClear,
                )
            } else {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = onDismiss,
                )
            }
        },
    ) {
        Column {
            Text(
                text = stringResource(R.string.ai_search_key_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            PjmTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_search_key_title),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            // 「去哪拿 Key」：用户最卡的一步就是找这个页面
            provider?.let { p ->
                Spacer(Modifier.height(8.dp))
                TextActionButton(
                    text = stringResource(R.string.ai_search_get_key),
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.keyUrl)))
                        }.onFailure {
                            AppNoticeBus.warning(title = cannotOpenMsg)
                        }
                    },
                )
            }
        }
    }
}

/**
 * 知识库「从文件导入」时系统选择器允许的类型。
 *
 * ### 为什么这么列
 *  - 以 text 开头的 MIME（text/plain、text/html、text/markdown…）：txt / md / html / csv；
 *  - epub / docx / odt / rtf / mobi 各自有标准 MIME；
 *  - **`application/octet-stream` 必须留着**：国内不少文件管理器把 epub、mobi
 *    报成这个通用类型，去掉之后用户在列表里根本看不到自己的书。
 *    多放进来没有风险 —— 真正能不能读由 [com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImporter]
 *    按扩展名判断，读不了会说清是哪一种读不了。
 */
private val KNOWLEDGE_MIME_TYPES =
    arrayOf(
        "text/*",
        "application/epub+zip",
        "application/pdf",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.oasis.opendocument.text",
        "application/rtf",
        "application/x-mobipocket-ebook",
        "application/octet-stream",
    )
