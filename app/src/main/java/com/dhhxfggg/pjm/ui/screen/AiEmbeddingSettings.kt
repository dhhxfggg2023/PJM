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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingIndex
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.screen.aiproviders.ApiKeyDialog
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

/**
 * 向量模型设置页。
 *
 * ### 为什么要单独一页
 * 向量模型和对话模型是两套东西：前者走 /embeddings，后者走 /chat/completions。
 * 旧版把语义检索塞在「长期记忆」组里，向量模型那一行看起来像记忆的一个子项，
 * 用户会以为「开了记忆就自动有向量」或「换聊天模型会顺手换向量模型」。
 *
 * 这一页只做三件事：开关语义检索、选一个**只用于检索**的向量模型、
 * 看索引状态并建立索引。对话模型只作为只读信息显示，提醒两者互不影响。
 */
@Composable
internal fun AiEmbeddingSettings(
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showEmbeddingPicker by remember { mutableStateOf(false) }
    var showKeyDialog by remember { mutableStateOf(false) }

    // Key 不在 DataStore 流里；从模型服务页切回来时主动重读，避免显示旧的「未保存」。
    // 以档案 id 为 key：档案还没加载完时先等它，加载完再读一次。
    val profileIds = state.profiles.map { it.id }
    LaunchedEffect(profileIds) { viewModel.refreshProviderKeys() }

    val embeddingProfile = state.profiles.firstOrNull { it.id == state.embeddingSettings.providerId }
    val embeddingModel = embeddingProfile?.models?.firstOrNull { it.id == state.embeddingSettings.modelId }

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.ai_embedding_title)) {
            Text(
                text = stringResource(R.string.ai_embedding_separate),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            // 只读：让用户一眼看到「聊天模型是哪个」，同时明确它不会被这里改掉。
            Text(
                text =
                    stringResource(R.string.ai_embedding_chat_model) +
                        "：" +
                        (state.providerSummary ?: stringResource(R.string.ai_embedding_chat_model_unset)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
            SettingsSwitch(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_embedding_enable),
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
                )
                // Key 归当前服务档案所有；这里只给出口，不复制第二份凭据。
                // 没有这个入口时，用户选完向量模型不知道去哪填 Key —— 而缺 Key
                // 的表现是第一次建索引才报 401。
                if (embeddingProfile != null) {
                    val hasKey = state.hasKeyOf[embeddingProfile.id] == true
                    SettingsButton(
                        icon = iconPack.setKey,
                        title = stringResource(R.string.ai_label_api_key),
                        description =
                            if (hasKey) {
                                stringResource(R.string.ai_embedding_key_set)
                            } else {
                                stringResource(R.string.ai_embedding_key_unset)
                            },
                        onClick = { showKeyDialog = true },
                    )
                }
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
        Spacer(Modifier.height(24.dp))
        SettingsBottomSpacer()
    }

    if (showEmbeddingPicker) {
        TaskModelPickerDialog(
            title = stringResource(R.string.ai_embedding_pick_title),
            description = stringResource(R.string.ai_embedding_pick_desc),
            emptyText = stringResource(R.string.ai_embedding_pick_empty),
            profiles = state.profiles,
            iconPack = iconPack,
            onlyEmbedding = true,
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

    if (showKeyDialog && embeddingProfile != null) {
        val keySavedMsg = stringResource(R.string.ai_key_saved)
        val keySaveFailedMsg = stringResource(R.string.ai_key_save_failed)
        ApiKeyDialog(
            profile = embeddingProfile,
            hasKey = state.hasKeyOf[embeddingProfile.id] == true,
            onSave = { key ->
                showKeyDialog = false
                viewModel.saveEmbeddingApiKey(embeddingProfile.id, key) { ok ->
                    if (ok) {
                        AppNoticeBus.success(title = keySavedMsg)
                    } else {
                        AppNoticeBus.warning(title = keySaveFailedMsg)
                    }
                }
            },
            onClear = {
                showKeyDialog = false
                viewModel.clearEmbeddingApiKey(embeddingProfile.id)
            },
            onDismiss = { showKeyDialog = false },
        )
    }
}
