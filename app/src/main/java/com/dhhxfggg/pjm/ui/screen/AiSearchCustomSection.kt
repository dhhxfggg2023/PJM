package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.search.CustomAuth
import com.dhhxfggg.pjm.domain.ai.search.CustomMethod
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchConfig
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchProtocol
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmSegmented
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 自定义搜索的完整设置弹窗：请求方法、鉴权、地址模板、POST 请求体模板、响应字段路径。
 *
 * 校验在现场做（isError + supportingText），保存前再统一校验一次：
 *  - 地址模板代入示例值后必须是有效的 http/https；
 *  - POST 请求体模板代入示例值后必须是合法 JSON；
 *  - 四条字段路径非空且是点号分隔的字段名/下标。
 * Key 本身加密存储；这里说明它怎么随请求发送，并在缺 Key 时提供「去填写 Key」直接跳到 Key 输入框。
 */
@Composable
internal fun CustomSearchDialog(
    settings: SearchSettings,
    onSave: (SearchSettings) -> Unit,
    onFillKey: () -> Unit,
    onDismiss: () -> Unit,
) {
    val initial = settings.custom
    var method by remember { mutableStateOf(initial.method) }
    var auth by remember { mutableStateOf(initial.auth) }
    var body by remember { mutableStateOf(initial.bodyTemplate) }
    var resultsPath by remember { mutableStateOf(initial.resultsPath) }
    var titlePath by remember { mutableStateOf(initial.titlePath) }
    var urlPath by remember { mutableStateOf(initial.urlPath) }
    var snippetPath by remember { mutableStateOf(initial.snippetPath) }
    var tried by remember { mutableStateOf(false) }

    val endpoint = settings.endpoint?.trim().orEmpty()
    val config =
        CustomSearchConfig(
            auth = auth,
            method = method,
            bodyTemplate = body,
            resultsPath = resultsPath.trim(),
            titlePath = titlePath.trim(),
            urlPath = urlPath.trim(),
            snippetPath = snippetPath.trim(),
        )
    val issues = CustomSearchProtocol.issues(config, endpoint)
    val showUrlError = tried && CustomSearchProtocol.urlTemplateIssue(endpoint) != null
    val showBodyError =
        (tried || body.isNotBlank()) &&
            method == CustomMethod.POST &&
            CustomSearchProtocol.bodyTemplateIssue(config) != null
    val needsKey = config.requiresKey(endpoint) && settings.apiKey.isNullOrBlank()
    val keyNoteRes =
        if (needsKey) R.string.ai_search_custom_need_key else R.string.ai_search_custom_key_note

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_search_custom_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_search_save),
                onClick = {
                    tried = true
                    if (CustomSearchProtocol.urlTemplateIssue(endpoint) == null && issues.isEmpty()) {
                        onSave(settings.copy(custom = config, providerId = SearchProvider.CUSTOM.id))
                    }
                },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(
                text = stringResource(keyNoteRes),
                style = MaterialTheme.typography.bodySmall,
                color = if (needsKey) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
            )
            if (needsKey) {
                TextActionButton(
                    text = stringResource(R.string.ai_search_custom_fill_key),
                    onClick = onFillKey,
                )
                Spacer(Modifier.height(PjmSpacing.Compact))
            }
            SettingsOptionLabel(stringResource(R.string.ai_search_custom_method))
            PjmSegmented(
                options = listOf("GET", "POST"),
                selectedIndex = if (method == CustomMethod.GET) 0 else 1,
                onSelect = { method = if (it == 0) CustomMethod.GET else CustomMethod.POST },
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            SettingsOptionLabel(stringResource(R.string.ai_search_custom_auth))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
            ) {
                CustomAuth.entries.forEach { option ->
                    PjmChip(
                        selected = auth == option,
                        onClick = { auth = option },
                        label = stringResource(customAuthLabelRes(option)),
                    )
                }
            }
            Spacer(Modifier.height(PjmSpacing.Compact))
            PathField(
                value = resultsPath,
                onValueChange = { resultsPath = it },
                labelRes = R.string.ai_search_custom_results_path,
                invalid = !CustomSearchProtocol.isValidPath(resultsPath.trim()),
                errorRes = R.string.ai_search_custom_invalid_results_path,
            )
            Spacer(Modifier.height(PjmSpacing.Small))
            PathField(
                value = titlePath,
                onValueChange = { titlePath = it },
                labelRes = R.string.ai_search_custom_title_path,
                invalid = !CustomSearchProtocol.isValidPath(titlePath.trim()),
                errorRes = R.string.ai_search_custom_invalid_title_path,
            )
            Spacer(Modifier.height(PjmSpacing.Small))
            PathField(
                value = urlPath,
                onValueChange = { urlPath = it },
                labelRes = R.string.ai_search_custom_url_path,
                invalid = !CustomSearchProtocol.isValidPath(urlPath.trim()),
                errorRes = R.string.ai_search_custom_invalid_url_path,
            )
            Spacer(Modifier.height(PjmSpacing.Small))
            PathField(
                value = snippetPath,
                onValueChange = { snippetPath = it },
                labelRes = R.string.ai_search_custom_snippet_path,
                invalid = !CustomSearchProtocol.isValidPath(snippetPath.trim()),
                errorRes = R.string.ai_search_custom_invalid_snippet_path,
            )
            if (method == CustomMethod.POST) {
                Spacer(Modifier.height(PjmSpacing.Compact))
                PjmTextField(
                    value = body,
                    onValueChange = { body = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.ai_search_custom_body),
                    supportingText =
                        if (showBodyError) {
                            stringResource(R.string.ai_search_custom_invalid_body)
                        } else {
                            stringResource(R.string.ai_search_custom_help_placeholders)
                        },
                    isError = showBodyError,
                    singleLine = false,
                    minLines = 3,
                )
            } else {
                Spacer(Modifier.height(PjmSpacing.Compact))
                HintText(stringResource(R.string.ai_search_custom_help_placeholders), error = false)
            }
            Spacer(Modifier.height(PjmSpacing.Small))
            HintText(stringResource(R.string.ai_search_custom_help_paths), error = false)
            if (showUrlError) {
                Spacer(Modifier.height(PjmSpacing.Small))
                Text(
                    text = stringResource(R.string.ai_search_custom_invalid_url),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun PathField(
    value: String,
    onValueChange: (String) -> Unit,
    labelRes: Int,
    invalid: Boolean,
    errorRes: Int,
) {
    PjmTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = stringResource(labelRes),
        supportingText = if (invalid) stringResource(errorRes) else null,
        isError = invalid,
        singleLine = true,
    )
}

@Composable
private fun HintText(
    text: String,
    error: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
