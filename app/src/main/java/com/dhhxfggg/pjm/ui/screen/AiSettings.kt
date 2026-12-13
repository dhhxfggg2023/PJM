package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

/**
 * AI 助手设置页 —— **总入口，不承载具体配置**。
 *
 * ### 为什么把原来的一整页拆开
 * 旧版把「模型服务、人格、长期记忆、知识库、语义检索、摘要、心情、
 * 联网搜索、授权、对话记录」放在同一条长列表里，一页三十多行、八组。
 * 用户要改一个开关，得先在两三屏里找它属于哪一组；而「向量模型」
 * 夹在记忆和知识之间，看起来像记忆的一部分，实际上它是独立的服务配置。
 *
 * 现在这一页只回答「去哪一页」，每一行都是一个明确的子页面：
 *  - **模型**：对话模型 / 向量模型，两个入口分开；
 *  - **人格**：人格库；
 *  - **记忆与知识**：记忆、知识库、候选、备份；
 *  - **后台任务**：长对话摘要、心情判断；
 *  - **联网搜索**：搜索服务与 Key；
 *  - **授权与工具**：授权范围与工具清单；
 *  - **对话记录**：清除全部记录。
 *
 * ### 为什么对话模型和向量模型分成两个入口
 * 两者是**不同的模型、不同的接口**：对话走 /chat/completions，
 * 向量走 /embeddings。放在同一个入口下，用户会以为「设了聊天模型
 * 就顺手能语义检索」，然后在第一次建索引时才发现要另选模型。
 * 这里把它们并排放在「模型」组里，但各自是独立的一行。
 */
@Composable
internal fun AiSettings(
    onOpenProviders: () -> Unit = {},
    onOpenPersonas: () -> Unit = {},
    onOpenMemory: () -> Unit = {},
    onOpenEmbedding: () -> Unit = {},
    onOpenTasks: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenPermissions: () -> Unit = {},
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showClearHistory by remember { mutableStateOf(false) }

    val historyClearedMsg = stringResource(R.string.ai_clear_history_done)
    val sessionCount = state.sessionCount

    // 向量模型那一行的摘要：和对话模型一样，先回答「现在生效的是什么」。
    val embeddingProfile = state.profiles.firstOrNull { it.id == state.embeddingSettings.providerId }
    val embeddingModel = embeddingProfile?.models?.firstOrNull { it.id == state.embeddingSettings.modelId }
    val vectorSummary =
        when {
            !state.embeddingSettings.enabled -> stringResource(R.string.ai_hub_vector_model_off)
            embeddingProfile != null && embeddingModel != null ->
                stringResource(
                    R.string.ai_hub_vector_model_on,
                    embeddingProfile.displayName + " · " + embeddingModel.label,
                )
            else -> stringResource(R.string.ai_embedding_model_unset)
        }

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        // ---- 模型：对话与向量是两个独立入口 ----
        SettingsCategory(title = stringResource(R.string.ai_hub_group_models)) {
            SettingsButton(
                icon = iconPack.setAi,
                title = stringResource(R.string.ai_hub_chat_model),
                description = state.providerSummary ?: stringResource(R.string.ai_hub_chat_model_unset),
                onClick = onOpenProviders,
            )
            SettingsButton(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_hub_vector_model),
                description = vectorSummary,
                onClick = onOpenEmbedding,
            )
        }

        // ---- 人格 ----
        SettingsCategory(title = stringResource(R.string.ai_personas_title)) {
            SettingsButton(
                icon = iconPack.persona,
                title = stringResource(R.string.ai_personas_manage),
                description =
                    stringResource(
                        R.string.ai_personas_manage_desc,
                        state.defaultPersona.name.ifBlank { stringResource(R.string.ai_personas_untitled) },
                        state.personaBook.personas.size,
                    ),
                onClick = onOpenPersonas,
            )
        }

        // ---- 记忆与知识 ----
        SettingsCategory(title = stringResource(R.string.ai_hub_group_memory)) {
            SettingsButton(
                icon = iconPack.persona,
                title = stringResource(R.string.settings_title_ai_memory),
                description = stringResource(R.string.ai_hub_memory_desc),
                onClick = onOpenMemory,
            )
        }

        // ---- 后台任务 ----
        SettingsCategory(title = stringResource(R.string.ai_hub_group_tasks)) {
            SettingsButton(
                icon = iconPack.actionRotate,
                title = stringResource(R.string.settings_title_ai_tasks),
                description = stringResource(R.string.ai_hub_tasks_desc),
                onClick = onOpenTasks,
            )
        }

        // ---- 联网搜索 ----
        SettingsCategory(title = stringResource(R.string.ai_hub_group_search)) {
            SettingsButton(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.settings_title_ai_search),
                description = stringResource(R.string.ai_hub_search_desc),
                onClick = onOpenSearch,
            )
        }

        // ---- 授权与工具 ----
        SettingsCategory(title = stringResource(R.string.ai_hub_group_permissions)) {
            SettingsButton(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.settings_title_ai_permissions),
                description = stringResource(R.string.ai_hub_permissions_desc),
                onClick = onOpenPermissions,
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
}
