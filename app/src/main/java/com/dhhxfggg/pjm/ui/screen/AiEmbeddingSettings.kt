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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingIndex
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

/**
 * 向量服务设置页。
 *
 * ### 为什么不再从对话模型档案里选
 * 向量服务和对话服务是两家、两套凭据、两个模型。DeepSeek 这类只提供对话的服务
 * 根本没有 /embeddings；让用户先去「对话模型」里建档案、再回来选模型，既绕路，
 * 也会把聊天 Key 和向量 Key 混成一份。这里自带服务地址、模型名与独立 Key。
 *
 * 这一页只做四件事：开关语义检索、配置向量服务、配置它的 Key、
 * 看索引状态并建立索引。对话模型不出现在这里。
 */
@Composable
internal fun AiEmbeddingSettings(
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showServiceDialog by remember { mutableStateOf(false) }
    var showKeyDialog by remember { mutableStateOf(false) }

    // Key 不在 DataStore 流里；进入页面时主动重读，避免显示旧状态。
    LaunchedEffect(Unit) { viewModel.refreshEmbeddingKey() }

    val settings = state.embeddingSettings
    val serviceConfigured = settings.baseUrl.isNotBlank() && settings.modelId.isNotBlank()

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.ai_embedding_title)) {
            Text(
                text = stringResource(R.string.ai_embedding_separate),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            SettingsSwitch(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_embedding_enable),
                description =
                    if (settings.enabled) {
                        stringResource(R.string.ai_embedding_enable_desc_on)
                    } else {
                        stringResource(R.string.ai_embedding_enable_desc_off)
                    },
                checked = settings.enabled,
                onCheckedChange = {
                    viewModel.saveEmbeddingSettings(settings.copy(enabled = it))
                },
            )
            if (settings.enabled) {
                SettingsButton(
                    icon = iconPack.setAi,
                    title = stringResource(R.string.ai_embedding_service),
                    description =
                        if (serviceConfigured) {
                            settings.baseUrl + " · " + settings.modelId
                        } else {
                            stringResource(R.string.ai_embedding_service_unset)
                        },
                    onClick = { showServiceDialog = true },
                )
                SettingsButton(
                    icon = iconPack.setKey,
                    title = stringResource(R.string.ai_label_api_key),
                    description =
                        if (state.embeddingHasKey) {
                            stringResource(R.string.ai_embedding_key_set)
                        } else {
                            stringResource(R.string.ai_embedding_key_unset)
                        },
                    onClick = { showKeyDialog = true },
                )
                Text(
                    text = stringResource(R.string.ai_embedding_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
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
                            modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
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
                            modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
                        )
                        if (status.total > 0 && !status.complete) {
                            Text(
                                text = stringResource(R.string.ai_embedding_status_partial),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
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
                state.semanticError?.let { failure ->
                    Text(
                        text = stringResource(R.string.ai_embedding_build_failed, semanticFailureText(failure)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair),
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
                        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair),
                    )
                }
            }
        }
        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }

    if (showServiceDialog) {
        EmbeddingServiceDialog(
            initialBaseUrl = settings.baseUrl,
            initialModelId = settings.modelId,
            onSave = { baseUrl, modelId ->
                showServiceDialog = false
                viewModel.saveEmbeddingSettings(settings.copy(baseUrl = baseUrl, modelId = modelId))
            },
            onDismiss = { showServiceDialog = false },
            onTest = { baseUrl, modelId, done -> viewModel.testEmbeddingService(baseUrl, modelId, done) },
            onFetchModels = { baseUrl, done -> viewModel.fetchEmbeddingModels(baseUrl, done) },
        )
    }

    if (showKeyDialog) {
        val keySavedMsg = stringResource(R.string.ai_key_saved)
        val keySaveFailedMsg = stringResource(R.string.ai_key_save_failed)
        EmbeddingKeyDialog(
            hasKey = state.embeddingHasKey,
            onSave = { key ->
                showKeyDialog = false
                viewModel.saveEmbeddingApiKey(key) { ok ->
                    if (ok) {
                        AppNoticeBus.success(title = keySavedMsg)
                    } else {
                        AppNoticeBus.warning(title = keySaveFailedMsg)
                    }
                }
            },
            onClear = {
                showKeyDialog = false
                viewModel.clearEmbeddingApiKey()
            },
            onDismiss = { showKeyDialog = false },
        )
    }
}
