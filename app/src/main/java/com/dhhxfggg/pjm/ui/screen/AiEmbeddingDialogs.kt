@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.ModelFetchResult
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingOutcome
import com.dhhxfggg.pjm.domain.ai.isEmbeddingModelId
import com.dhhxfggg.pjm.domain.util.UiText
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 配置向量服务：地址 + 模型名。
 *
 * 不提供「从对话模型里选」：向量服务常常是另一家。地址与模型必须能独立填写，
 * 否则 DeepSeek 这类没有 /embeddings 的服务会把整条路径堵死。
 */
@Composable
internal fun EmbeddingServiceDialog(
    initialBaseUrl: String,
    initialModelId: String,
    onSave: (baseUrl: String, modelId: String) -> Unit,
    onDismiss: () -> Unit,
    onTest: (baseUrl: String, modelId: String, onDone: (EmbeddingOutcome) -> Unit) -> Unit,
    onFetchModels: (baseUrl: String, onDone: (ModelFetchResult) -> Unit) -> Unit,
) {
    var baseUrl by remember { mutableStateOf(initialBaseUrl) }
    var modelId by remember { mutableStateOf(initialModelId) }
    var testing by remember { mutableStateOf(false) }
    // 测试结果保持类型化：弹窗打开期间切换应用语言时，失败原因跟着当前语言重算。
    var testedOk by remember { mutableStateOf(false) }
    var testOutcome by remember { mutableStateOf<EmbeddingOutcome?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var fetchResult by remember { mutableStateOf<UiText?>(null) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    val scheme = MaterialTheme.colorScheme
    val trimmedBase = baseUrl.trim().trimEnd('/')
    val trimmedModel = modelId.trim()
    val valid =
        (trimmedBase.startsWith("http://") || trimmedBase.startsWith("https://")) &&
            trimmedModel.isNotEmpty()

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_embedding_service_dialog_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_embedding_service_save),
                enabled = valid,
                onClick = { onSave(trimmedBase, trimmedModel) },
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.ai_cancel),
                onClick = onDismiss,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(
                text = stringResource(R.string.ai_embedding_service_dialog_desc),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
            )
            PjmTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_embedding_base_url),
                placeholder = "https://api.openai.com/v1",
                supportingText = stringResource(R.string.ai_embedding_base_url_hint),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            PjmTextField(
                value = modelId,
                onValueChange = { modelId = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_embedding_model_name),
                placeholder = "text-embedding-3-small",
                supportingText = stringResource(R.string.ai_embedding_model_name_hint),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
            )
            if (!valid && baseUrl.isNotBlank() && modelId.isNotBlank()) {
                Text(
                    text = stringResource(R.string.ai_embedding_service_invalid),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.error,
                    modifier = Modifier.padding(top = PjmSpacing.Tight),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = PjmSpacing.Hair),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Hair),
            ) {
                TextActionButton(
                    text = stringResource(if (testing) R.string.ai_embedding_testing else R.string.ai_embedding_test),
                    enabled = valid && !testing,
                    onClick = {
                        testing = true
                        testOutcome = null
                        onTest(trimmedBase, trimmedModel) { outcome ->
                            testing = false
                            testedOk = outcome is EmbeddingOutcome.Success
                            testOutcome = outcome
                        }
                    },
                )
                TextActionButton(
                    text = stringResource(if (fetching) R.string.ai_embedding_fetching else R.string.ai_embedding_fetch),
                    enabled = trimmedBase.isNotBlank() && !fetching,
                    onClick = {
                        fetching = true
                        fetchResult = null
                        fetchedModels = emptyList()
                        onFetchModels(trimmedBase) { result ->
                            fetching = false
                            when (result) {
                                is ModelFetchResult.Success -> {
                                    val embeddingLike = result.models.filter { isEmbeddingModelId(it.id) }
                                    val visible = (embeddingLike.ifEmpty { result.models }).map { it.id }
                                    // 有些网关会列出上百个模型；弹窗只展示前 30 个，避免把设置页撑爆。
                                    fetchedModels = visible.take(30)
                                    fetchResult =
                                        if (visible.isEmpty()) {
                                            UiText.StringResource(R.string.ai_embedding_fetch_empty)
                                        } else {
                                            UiText.StringResource(R.string.ai_embedding_fetch_ok, visible.size)
                                        }
                                }
                                is ModelFetchResult.HttpError ->
                                    fetchResult = UiText.StringResource(R.string.ai_embedding_fetch_failed, "HTTP ${result.code}")
                                is ModelFetchResult.Unreachable ->
                                    fetchResult = UiText.StringResource(R.string.ai_embedding_fetch_failed, result.detail ?: UiText.StringResource(R.string.ai_embedding_fetch_unreachable))
                                ModelFetchResult.Unparsable ->
                                    fetchResult = UiText.StringResource(R.string.ai_embedding_fetch_failed, UiText.StringResource(R.string.ai_embedding_fetch_unparsable))
                                ModelFetchResult.BlankUrl ->
                                    fetchResult = UiText.StringResource(R.string.ai_embedding_fetch_failed, UiText.StringResource(R.string.ai_embedding_fetch_blank))
                            }
                        }
                    },
                )
            }
            testOutcome?.let { outcome ->
                val message =
                    when (outcome) {
                        is EmbeddingOutcome.Success ->
                            stringResource(R.string.ai_embedding_test_ok, outcome.dimension)
                        is EmbeddingOutcome.Failure ->
                            stringResource(R.string.ai_embedding_test_failed, embeddingFailureText(outcome.reason))
                    }
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (testedOk) scheme.primary else scheme.error,
                    modifier = Modifier.padding(top = PjmSpacing.Hair),
                )
            }
            fetchResult?.let { text ->
                Text(
                    text = text.asString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = PjmSpacing.Hair),
                )
            }
            if (fetchedModels.isNotEmpty()) {
                fetchedModels.forEach { id ->
                    TextActionButton(
                        text = id,
                        onClick = { modelId = id },
                    )
                }
            }
        }
    }
}

/**
 * 向量服务自己的 API Key。
 *
 * 不复用 [com.dhhxfggg.pjm.ui.screen.aiproviders.ApiKeyDialog]：那个弹窗的说明与
 * 服务商链接都围绕对话档案，放在这里会把「聊天 Key」和「向量 Key」再次混在一起。
 */
@Composable
internal fun EmbeddingKeyDialog(
    hasKey: Boolean,
    onSave: (apiKey: String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var key by remember { mutableStateOf("") }
    val scheme = MaterialTheme.colorScheme

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_label_api_key),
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
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.ai_embedding_key_desc),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
            )
            PjmTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_label_api_key),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
            )
            if (hasKey) {
                Text(
                    text = stringResource(R.string.ai_embedding_key_set),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = PjmSpacing.Tight),
                )
            }
        }
    }
}
