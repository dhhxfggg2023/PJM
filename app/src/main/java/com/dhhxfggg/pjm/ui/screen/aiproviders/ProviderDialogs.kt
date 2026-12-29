package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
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
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.PresetSage
import com.dhhxfggg.pjm.ui.theme.iconTintOnBlock
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import kotlin.math.absoluteValue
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
                modifier = Modifier.padding(bottom = PjmSpacing.Hair),
            )
            Text(
                text = stringResource(R.string.ai_providers_reasoning_hint),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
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
                // 只列 supportedEfforts 时，官方接口的 /models 只回 {"id":...} ——
                // 于是对话框里永远只有「不指定」一项，用户以为这功能坏了。
                // 代价是选到不支持的档位可能 400，所以下面那段提示必须说清楚。
                val efforts = model.supportedEfforts.ifEmpty { AiReasoningEffort.genericEntries }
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
                    modifier = Modifier.padding(top = PjmSpacing.Compact),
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
                .clip(AppShapes.chip)
                .selectable(selected = selected, onClick = onClick)
                .padding(vertical = 11.dp, horizontal = PjmSpacing.Small),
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
 * 预设图标块的配色表。
 *
 * 与列表卡上的图标块同源：颜色按**预设 id** 派生（见 [PresetTile]），
 * 同一家服务在列表和这里永远是同一种颜色，新增预设自动获得配色。
 */
private val presetTilePalette =
    listOf(
        PresetDustyBlue,
        PresetSage,
        PresetAmber,
        PresetRose,
        PresetLavender,
        PresetForest,
        PresetBiliPink,
    )

/**
 * 预设选择弹窗。
 *
 * ### 为什么是图标网格而不是一行一项的列表
 * 预设只有寥寥几项，一行一项时每项都要横跨整个弹窗宽度去承载一个短名字，
 * 下半屏就全是空白，还得滚动才能看全。改成一行三个的网格后
 * **一屏就能看完**，颜色方块也让每家服务一眼可辨 —— 比读名字快。
 *
 * ### 每个格子只有一个颜色方块 + 一行名字
 * 预设里的 `note` 说明文字在网格里**不再显示**：格子宽度只有屏幕的三分之一，
 * 一句话必然被截成省略号，剩下的几个字比没有更让人困惑；
 * 而说明本身是「价格低」「长上下文」这类**辅助信息**，不参与选择决策。
 * 同理，服务地址也留在详情页里 —— 它已经填好了，不需要在这里再读一遍。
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
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_providers_pick_preset),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        // 固定三列：预设数量少，列数不随宽度变化，字也不会因为格子太窄而全被截断。
        // 不再自带 heightIn —— [PjmAeroDialog] 的正文区已经统一限高（见其 CONTENT_MAX_HEIGHT），
        // 这几项按三列排也就是三行，一屏放得下，不需要再引入一个内层滚动。
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(PjmSpacing.Tight),
            horizontalArrangement = Arrangement.spacedBy(PjmSpacing.CardGap),
            verticalArrangement = Arrangement.spacedBy(PjmSpacing.CardGap),
        ) {
            items(presets, key = { it.id }) { preset ->
                PresetTile(preset = preset, onClick = { onPick(preset) })
            }
        }
    }
}

/**
 * 网格里的一个预设格子：彩色渐变图标块 + 下方一行名字。
 *
 * 整格可点，圆角裁剪之后再加 `clickable`，水波纹才不会溢出到相邻格子。
 * 没有「选中」状态：点一下就直接进入详情页，选中与否由详情页里的档案体现。
 */
@Composable
private fun PresetTile(
    preset: AiProviderPreset,
    onClick: () -> Unit,
) {
    val iconPack = rememberIconPack()
    val color = presetTilePalette[(preset.id.hashCode().absoluteValue) % presetTilePalette.size]
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.panel)
                .clickable(onClick = onClick)
                .padding(vertical = PjmSpacing.Tight),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier =
                Modifier
                    .size(64.dp)
                    .clip(AppShapes.panel)
                    .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.70f)))),
            contentAlignment = Alignment.Center,
        ) {
            // 和列表里的服务卡用同一套品牌标识（[providerBrandIcon]）：
            // 这里以前一律画 `iconPack.setAi` 那个机器人，于是「选哪家服务」时
            // 每个格子都长一样，用户只能读文字分辨 —— 图标等于没有。
            val brand = providerBrandIcon(preset.id)
            if (brand != null) {
                Icon(
                    painter = painterResource(brand),
                    contentDescription = null,
                    // 图标色按色块对比度选，浅色块上用深图标，不做「一律白图标」
                    tint = iconTintOnBlock(color),
                    modifier = Modifier.size(28.dp),
                )
            } else {
                // 没有品牌标识的预设（自定义）仍用机器人图标，而不是留一个空框
                Icon(
                    imageVector = iconPack.setAi,
                    contentDescription = null,
                    tint = iconTintOnBlock(color),
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(Modifier.height(PjmSpacing.Tight))
        Text(
            text = presetTileNameRes(preset.id)?.let { stringResource(it) } ?: preset.name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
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
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
            )
            PjmTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_label_api_key),
                singleLine = true,
                // 密码级遮蔽：API Key 是凭据，明文显示会被录屏/旁观看到
                visualTransformation = @Suppress("DEPRECATION") PasswordVisualTransformation(),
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
                    modifier = Modifier.padding(top = PjmSpacing.Tight),
                )
            }
            // 「去哪拿 Key」：预设里带了链接就做成可点的 —— 用户最卡的一步就是找 Key。
            preset?.apiKeyUrl?.let { url ->
                Spacer(Modifier.height(PjmSpacing.Small))
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(AppShapes.chip)
                            .border(
                                width = 0.8.dp,
                                color = scheme.outlineVariant,
                                shape = AppShapes.chip,
                            ).clickable {
                                val intent =
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(url),
                                    )
                                runCatching { context.startActivity(intent) }
                                    .onFailure { AppNoticeBus.warning(title = cannotOpenBrowserMsg) }
                            }.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = iconPack.actionExternalLink,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(PjmSpacing.Small))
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
                        Spacer(Modifier.height(PjmSpacing.Small))
                        Surface(
                            shape = AppShapes.chip,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        ) {
                            Text(
                                text = result.reply,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = 9.dp),
                            )
                        }
                    }
                }

            is AiProviderTester.TestResult.Failed ->
                Text(
                    text = result.reason.asString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
        }
    }
}

/**
 * 手动输入模型名。
 *
 * ### 为什么需要它
 * 模型列表只有两个来源：预设的出厂值、服务端 `/models` 的识别结果。
 * 「自定义」预设没有出厂值，网关不支持（或要特定 Key 才允许）列模型时列表就是空的 ——
 * 于是填完地址与 Key，「设为当前使用」永远是灰的，而界面上只写着一句
 * 「可以直接手动输入模型名」，没有任何能输入的地方。这一页就是那个地方。
 *
 * 输入值是请求体里 `model` 字段的原样内容（服务端文档里那份名字），
 * 所以不做任何「猜全名」的补全：猜错只会换来一个指不到原因的 404。
 */
@Composable
internal fun ManualModelDialog(
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_providers_add_model_manual),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_save),
                enabled = name.isNotBlank(),
                onClick = { onSave(name.trim()) },
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.ai_cancel),
                onClick = onDismiss,
            )
        },
    ) {
        Column {
            Text(
                text = stringResource(R.string.ai_providers_add_model_manual_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Compact),
            )
            PjmTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_providers_label_model_id),
                singleLine = true,
            )
        }
    }
}
