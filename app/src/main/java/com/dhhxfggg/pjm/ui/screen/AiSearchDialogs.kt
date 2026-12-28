@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.search.CustomSearchProtocol
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import com.dhhxfggg.pjm.domain.ai.search.isValidHttpUrl
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 搜索服务 Key 的输入弹窗。
 *
 * ### 为什么不复用模型 Key 的那个弹窗
 * 两者字段一样，但**说明文字必须不同**：模型 Key 那个讲的是「这份档案的凭据」，
 * 而这里最容易犯的错是把**对话模型的 Key** 填进来 —— 不同平台、不同账号，
 * 填错了只会一直无权限，而错误信息完全指不到这一层。
 * SearXNG 的访问令牌与 DeepSeek 的搜索专用 Key 都是可选的，说明文字随之切换。
 */
@Composable
internal fun SearchKeyDialog(
    provider: SearchProvider,
    settings: SearchSettings,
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
        title = stringResource(searchKeyTitleRes(provider)),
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
                text = stringResource(searchKeyDescRes(provider)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
            )
            PjmTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(searchKeyTitleRes(provider)),
                placeholder = optionalKeyPlaceholder(provider),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            // 「去哪拿 Key」：只有申请页存在时才显示；自建 SearXNG / 自定义接口没有统一申请页
            if (provider.keyUrl.isNotEmpty()) {
                Spacer(Modifier.height(PjmSpacing.Small))
                TextActionButton(
                    text = stringResource(R.string.ai_search_get_key),
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(provider.keyUrl)))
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
 * 服务地址弹窗：SearXNG 填实例地址（http/https，可带路径前缀，保存时去掉尾部斜杠）；
 * CUSTOM 填请求 URL 模板（保存时即时校验代入示例值后是否为有效 http/https 地址）。
 */
@Composable
internal fun SearchEndpointDialog(
    provider: SearchProvider,
    current: String?,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val initial = current.orEmpty()
    var text by remember { mutableStateOf(initial) }
    val trimmed = text.trim()
    val isSearxng = provider == SearchProvider.SEARXNG
    val errorRes: Int? =
        when {
            trimmed.isEmpty() -> null
            isSearxng -> if (isValidHttpUrl(trimmed.trimEnd('/'))) null else R.string.ai_search_endpoint_invalid
            else ->
                CustomSearchProtocol
                    .urlTemplateIssue(trimmed)
                    ?.let { customIssueMessageRes(it) }
        }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(endpointTitleRes(provider)),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_search_save),
                enabled = trimmed.isNotEmpty() && errorRes == null,
                onClick = { onSave(if (isSearxng) trimmed.trimEnd('/') else trimmed) },
            )
        },
        dismissButton = {
            if (initial.isNotBlank()) {
                TextActionButton(text = stringResource(R.string.ai_search_endpoint_clear), onClick = onClear)
            } else {
                TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
            }
        },
    ) {
        Column {
            Text(
                text = stringResource(if (isSearxng) R.string.ai_search_endpoint_desc_searxng else R.string.ai_search_endpoint_desc_custom),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
            )
            PjmTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(endpointTitleRes(provider)),
                placeholder =
                    if (isSearxng) {
                        "https://searx.example.com"
                    } else {
                        stringResource(R.string.ai_search_endpoint_placeholder_custom)
                    },
                supportingText = errorRes?.let { stringResource(it) },
                isError = errorRes != null,
                singleLine = true,
            )
            if (isSearxng) {
                Spacer(Modifier.height(PjmSpacing.Small))
                Text(
                    text = stringResource(R.string.ai_search_endpoint_hint_searxng),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 把 Key 弹窗的占位提示收成一处：SearXNG 可选令牌未填时明确说「无令牌访问」 */
@Composable
internal fun optionalKeyPlaceholder(provider: SearchProvider): String? =
    when (provider) {
        SearchProvider.DEEPSEEK -> stringResource(R.string.ai_search_key_optional_unset_deepseek)
        SearchProvider.SEARXNG -> stringResource(R.string.ai_search_key_optional_unset_searxng)
        else -> null
    }
