package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderPreset
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderTester
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

// ---------------------------------------------------------------------------
// 弹窗
// ---------------------------------------------------------------------------

/**
 * 思考强度选择弹窗。
 *
 * 只列**这个模型声明支持**的档位，外加一个「不指定」。
 * 「不指定」= 不发送 `reasoning_effort`，由服务端用自己的默认值。
 */
@Composable
internal fun ReasoningDialog(
    model: AiModelEntry,
    onPick: (AiReasoningEffort?) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_providers_reasoning),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            Text(
                text = model.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            Text(
                text = stringResource(R.string.ai_providers_reasoning_hint),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                // 「不指定」排第一个：它是最安全的默认值，不该埋在列表末尾
                item {
                    ReasoningOption(
                        label = stringResource(R.string.ai_providers_reasoning_off),
                        selected = model.reasoningEffort == null,
                        onClick = { onPick(null) },
                    )
                }
                // 服务端没声明档位时（OpenAI / DeepSeek 官方接口都不声明），
                // 退回**完整档位表**让用户自己选。
                // 旧实现只列 supportedEfforts，而官方接口的 /models 只回 {"id":...} ——
                // 于是对话框里永远只有「不指定」一项，用户以为这功能坏了。
                // 代价是选到不支持的档位可能 400，所以下面那段提示必须说清楚。
                val efforts = model.supportedEfforts.ifEmpty { AiReasoningEffort.entries }
                items(efforts, key = { it.wire }) { effort ->
                    ReasoningOption(
                        label = effortLabel(effort),
                        selected = model.reasoningEffort == effort,
                        onClick = { onPick(effort) },
                    )
                }
            }
            if (model.supportedEfforts.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_providers_reasoning_undeclared),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ReasoningOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .selectable(selected = selected, onClick = onClick)
                .padding(vertical = 11.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) scheme.primary else scheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = iconPack.actionCheck,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * 预设选择弹窗。
 *
 * ### 每项只占两行
 * 「名字 + 说明」。地址**不在这里显示** —— 它在详情页里，而且已经填好了；
 * 摆在选择列表里只会把每项撑成三行，七项加起来超过弹窗高度，
 * 最后两项会被截掉半行（实测过，看起来像界面坏了）。
 *
 * ### 这里**不**让用户先填地址
 * 放个地址输入框在这里，等于把「选服务」和「配服务」两步混成一步。
 * 更实际的做法是选一个预设先进详情页 —— 地址已经填好，
 * 而且进去之后会**自动识别模型**，用户只需要补 Key。
 * 「自定义」预设是例外：它的地址是空的，进去自己填。
 */
@Composable
internal fun PresetPickerDialog(
    presets: List<AiProviderPreset>,
    onPick: (AiProviderPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val iconPack = rememberIconPack()
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_providers_pick_preset),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            items(presets, key = { it.id }) { preset ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onPick(preset) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        preset.note?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Icon(
                        imageVector = iconPack.actionChevron,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/**
 * API Key 弹窗。
 *
 * Key 属于**某一份档案** —— 所以它在档案详情里，而不是设置页的全局位置。
 * 切换服务时不会串。
 *
 * ### 用「保存」按钮而不是自动保存
 * 输入到一半的半截 Key 不该落库：半截 Key 会让后续每次调用都 401，
 * 而用户以为自己已经填完了。
 */
@Composable
internal fun ApiKeyDialog(
    profile: AiProviderProfile,
    hasKey: Boolean,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var key by remember { mutableStateOf("") }
    val context = LocalContext.current
    val iconPack = rememberIconPack()
    val preset = AiProviderPresets.byId(profile.presetId)
    val scheme = MaterialTheme.colorScheme
    val cannotOpenBrowserMsg = stringResource(R.string.ai_providers_cannot_open_browser)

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
        Column {
            Text(
                text = stringResource(R.string.ai_desc_api_key),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            PjmTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_label_api_key),
                singleLine = true,
                // 密码级遮蔽：API Key 是凭据，明文显示会被录屏/旁观看到
                visualTransformation = PasswordVisualTransformation(),
                // 刻意不用 KeyboardType.Password：那会让第三方输入法换成「安全键盘」，
                // 没有剪贴板入口。API Key 只能粘贴，不能用那种键盘。
                // 遮蔽由上面的 visualTransformation 负责，与输入法无关。
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        autoCorrectEnabled = false,
                    ),
            )
            if (hasKey) {
                Text(
                    text = stringResource(R.string.ai_providers_key_set),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            // 「去哪拿 Key」：预设里带了链接就做成可点的 —— 用户最卡的一步就是找 Key。
            preset?.apiKeyUrl?.let { url ->
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .border(
                                width = 0.8.dp,
                                color = scheme.outlineVariant,
                                shape = RoundedCornerShape(10.dp),
                            ).clickable {
                                val intent =
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(url),
                                    )
                                runCatching { context.startActivity(intent) }
                                    .onFailure { AppNoticeBus.warning(title = cannotOpenBrowserMsg) }
                            }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = iconPack.actionExternalLink,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.ai_providers_get_key),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.primary,
                    )
                }
            }
        }
    }
}

/**
 * 连通性自检结果。
 *
 * 成功时把模型的回话给用户看 —— 「通了」这两个字没有说服力，
 * 一句真实的回话才有。
 */
@Composable
internal fun TestResultDialog(
    result: AiProviderTester.TestResult,
    onDismiss: () -> Unit,
) {
    val okTitle = stringResource(R.string.ai_providers_test_ok)
    val failTitle = stringResource(R.string.ai_providers_test_fail)
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = if (result is AiProviderTester.TestResult.Success) okTitle else failTitle,
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        when (result) {
            is AiProviderTester.TestResult.Success ->
                Column {
                    Text(
                        text = stringResource(R.string.ai_providers_test_ok_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (result.reply.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        ) {
                            Text(
                                text = result.reply,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            )
                        }
                    }
                }

            is AiProviderTester.TestResult.Failed ->
                Text(
                    text = result.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
        }
    }
}
