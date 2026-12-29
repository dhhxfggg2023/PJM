package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.ModelFetchResult
import com.dhhxfggg.pjm.domain.ai.isEmbeddingModelId
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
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

/** 一个服务在列表里的卡片 */
@Composable
internal fun ProviderCard(
    profile: AiProviderProfile,
    isActive: Boolean,
    hasKey: Boolean,
    onClick: () -> Unit,
    onSetActive: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    // 插件档案没有 baseUrl / API Key：登录由插件自己的设备码流程负责，
    // 不能按内置预设的「缺 Key」口径提示（会显示成「未配置服务地址」「未保存 Key」）。
    val needsKey = if (profile.isPluginProfile) false else (AiProviderPresets.byId(profile.presetId)?.requiresApiKey ?: true)
    val alpha = if (profile.enabled) 1f else 0.55f

    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        // 「正在使用」的卡片用主色淡淡铺一层 + 主色描边。
        // 只靠一个「使用中」小标签区分是不够的：列表长了以后，
        // 用户扫视时看到的是几块一样的白卡。
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (isActive) {
                        scheme.primaryContainer.copy(alpha = 0.42f)
                    } else {
                        scheme.surface.copy(alpha = 0.82f)
                    },
            ),
        border =
            BorderStroke(
                width = if (isActive) 1.dp else 0.5.dp,
                color = if (isActive) scheme.primary.copy(alpha = 0.45f) else scheme.outlineVariant,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = PjmSpacing.Roomy, end = PjmSpacing.Small, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProviderIconBox(profile)
            Spacer(Modifier.width(13.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = profile.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isActive) scheme.primary else scheme.onSurface.copy(alpha = alpha),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // 两个标记互斥，不能同时出现。
                    // 用两个独立的 if 时，一份「当前使用中」的档案被停用后，
                    // 「使用中」和「已停用」会并排挂在同一行 —— 一个说在用、一个说停了，
                    // 用户完全不知道到底哪个是真的。
                    // 事实是：停用了就不再是「正在用」，所以停用优先。
                    if (!profile.enabled) {
                        Spacer(Modifier.width(PjmSpacing.Small))
                        Badge(stringResource(R.string.ai_providers_disabled), scheme.onSurfaceVariant)
                    } else if (isActive) {
                        Spacer(Modifier.width(PjmSpacing.Small))
                        Badge(stringResource(R.string.ai_providers_in_use), scheme.primary)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text =
                        profile.currentModel?.label
                            ?: profile.currentModelId.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.ai_providers_no_model),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurfaceVariant.copy(alpha = alpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    // 插件档案没有用户填写的服务地址（连接目标由插件决定），
                    // 不能显示成「未设置服务地址」—— 那会让用户以为它没配好。
                    text = profile.baseUrl.ifBlank { if (profile.isPluginProfile) stringResource(R.string.ai_plugin_profile_badge) else stringResource(R.string.ai_providers_no_url) },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.62f * alpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                rowWarning(profile, needsKey, hasKey)?.let {
                    Spacer(Modifier.height(PjmSpacing.Hair))
                    Text(text = it, style = MaterialTheme.typography.labelSmall, color = scheme.error)
                }
            }
            // 右侧只留一个「设为当前」的快捷按钮：
            // 那是列表上唯一**不需要看细节就能做**的决定。
            // 其余操作都在详情页里 —— 手机上每张卡挤三个图标按钮，
            // 命中区会互相挨着，误触率很高。
            if (!isActive && profile.enabled && profile.isComplete) {
                PjmIconButton(
                    icon = iconPack.actionRadioChecked,
                    contentDescription = stringResource(R.string.ai_providers_set_active),
                    onClick = onSetActive,
                )
            } else {
                Icon(
                    imageVector = iconPack.actionChevron,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * 服务卡片左侧的彩色图标块 —— 与主页分类卡、设置项完全一致的语言：
 * 渐变圆角方块 + 白色图标。
 *
 * 颜色按**预设 id** 派生：同一家的服务永远是同一种颜色，
 * 新增预设自动获得配色，不用逐个手写。
 */
@Composable
private fun ProviderIconBox(profile: AiProviderProfile) {
    val palette =
        listOf(
            PresetDustyBlue,
            PresetSage,
            PresetAmber,
            PresetRose,
            PresetLavender,
            PresetForest,
            PresetBiliPink,
        )
    val color = palette[(profile.presetId.hashCode().absoluteValue) % palette.size]
    val brand = providerBrandIcon(profile.presetId)
    Box(
        modifier =
            Modifier
                .size(PjmSpacing.IconBox)
                .clip(RoundedCornerShape(13.dp))
                .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.70f)))),
        contentAlignment = Alignment.Center,
    ) {
        if (brand != null) {
            // 品牌标识：白色单色压在同色渐变块上 ——
            // 各家标志本身是单色的，填白后与「一家的服务永远同一种颜色」这套规则共存。
            Icon(
                painter = painterResource(brand),
                contentDescription = null,
                tint = iconTintOnBlock(color),
                modifier = Modifier.size(22.dp),
            )
        } else {
            // 没有品牌标识的服务（自定义、以及还没收进来的厂商）用**首字母**：
            // 比所有服务共用一个机器人图标强得多 —— 一眼能区分「这是哪一份档案」。
            Text(
                text = providerInitial(profile),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = iconTintOnBlock(color),
            )
        }
    }
}

/**
 * 首字母：优先取显示名，其次取域名。
 *
 * 中文名（「智谱」「自定义」）取第一个字；英文名取首字母大写。
 * 两者都不是时用「·」占位，而不是画一个空框。
 */
internal fun providerInitial(profile: AiProviderProfile): String {
    val name = profile.displayName.trim()
    val host =
        profile.baseUrl
            .substringAfter("://")
            .substringBefore('/')
    val source =
        name.takeIf { it.isNotEmpty() }
            ?: host.takeIf { it.isNotEmpty() }
            ?: return "·"
    return source.first().uppercaseChar().toString()
}

/**
 * 预设 id → 品牌图标。
 *
 * 图标来自 simple-icons（CC0）与 lobe-icons（MIT），商标归各公司，仅用于标识服务来源。
 * 新增预设时在这里加一行即可；没有对应图标就返回 null，界面回落到首字母。
 */
internal fun providerBrandIcon(presetId: String): Int? =
    when (presetId) {
        "deepseek" -> R.drawable.ic_provider_deepseek
        "zhipu" -> R.drawable.ic_provider_zhipu
        "moonshot" -> R.drawable.ic_provider_moonshot
        "openai" -> R.drawable.ic_provider_openai
        "ollama" -> R.drawable.ic_provider_ollama
        "lmstudio" -> R.drawable.ic_provider_lmstudio
        else -> null
    }

/**
 * 一行里要提示的异常状态；没有就返回 null。
 *
 * ### 为什么这里**不再**重复副标题已有的信息
 * 这张卡已经有「模型名」「地址」两条副标题，没设时它们自己会说
 * 「未设置模型名」「未设置服务地址」。再在下面补一条同样的红字，
 * 屏幕上就是同一句话说两遍，看起来像界面坏了。
 *
 * 所以这里只补一件副标题**没说**的事：缺 Key（地址、模型都在，只差凭据）。
 */
@Composable
private fun rowWarning(
    profile: AiProviderProfile,
    needsKey: Boolean,
    hasKey: Boolean,
): String? =
    if (needsKey && !hasKey && profile.baseUrl.isNotBlank() && profile.currentModelName.isNotBlank()) {
        stringResource(R.string.ai_providers_no_key)
    } else {
        null
    }

/** 小圆角标签（「使用中」「已停用」） */
@Composable
private fun Badge(
    text: String,
    color: Color,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier =
            Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(color.copy(alpha = 0.14f))
                .padding(horizontal = PjmSpacing.Tight, vertical = 1.dp),
    )
}

/**
 * 识别失败的具体原因。
 *
 * 每一档都给出**下一步该做什么**，而不是「失败了」——
 * 用户看到「Key 无效」会去重新填 Key，看到「连不上」会去检查地址，
 * 看到「服务返回 404」会去确认地址有没有写成 `/v1`。
 * 一句「请检查地址或 Key」等于什么都没说。
 */
@Composable
internal fun detectFailureHint(failure: ModelFetchResult?): String =
    when (failure) {
        is ModelFetchResult.HttpError ->
            when (failure.code) {
                401, 403 -> stringResource(R.string.ai_providers_detect_unauthorized, failure.code)
                404 -> stringResource(R.string.ai_providers_detect_not_found)
                else -> stringResource(R.string.ai_providers_detect_http_error, failure.code)
            }

        is ModelFetchResult.Unreachable -> stringResource(R.string.ai_providers_detect_unreachable)
        ModelFetchResult.Unparsable -> stringResource(R.string.ai_providers_detect_unparsable)
        ModelFetchResult.BlankUrl -> stringResource(R.string.ai_providers_detect_no_url)
        // 成功 / 还没识别过：给通用说明（服务不支持 /models 时也要能读懂）
        else -> stringResource(R.string.ai_providers_models_failed_hint)
    }

/**
 * 插件档案的模型识别失败提示。
 *
 * 插件档案没有用户填写的服务地址和 API Key，拉取失败时让用户「检查地址或 Key」是误导；
 * 真正可操作的是：确认已登录插件账号、插件已启用，然后重试。
 */
@Composable
internal fun pluginDetectFailureHint(failure: ModelFetchResult?): String =
    when (failure) {
        is ModelFetchResult.Unreachable -> {
            val detail = failure.detail
            if (detail == null) {
                stringResource(R.string.ai_providers_plugin_detect_failed_hint)
            } else {
                stringResource(R.string.ai_providers_plugin_detect_failed_detail, detail.asString())
            }
        }
        else -> stringResource(R.string.ai_providers_plugin_detect_failed_hint)
    }

/**
 * 模型列表里的一行。
 *
 * 左边一列是「当前模型」的单选点；中间是模型名（有服务端给的
 * 好看名字就用它，`id` 放在下面小字里 —— 排查问题时需要 id）；
 * 右边是思考强度标签。
 *
 * 当前模型整行垫一层主色淡底：只换文字颜色的话，
 * 在一屏十行里那点色差根本看不出来「哪一行是现在生效的」。
 */
@Composable
internal fun ModelRow(
    model: AiModelEntry,
    selected: Boolean,
    onClick: () -> Unit,
    onReasoning: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.item)
                .background(if (selected) scheme.primary.copy(alpha = 0.08f) else Color.Transparent)
                .clickable(enabled = !selected, onClick = onClick)
                .padding(horizontal = PjmSpacing.Small, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (selected) iconPack.actionRadioChecked else iconPack.actionTag,
            contentDescription = null,
            tint = if (selected) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(PjmIconSize.Row),
        )
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = model.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) scheme.primary else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (model.label != model.id) {
                Text(
                    text = model.id,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isEmbeddingModelId(model.id)) {
            Text(
                text = stringResource(R.string.ai_model_badge_embedding),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.primary,
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(scheme.primary.copy(alpha = 0.1f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(PjmSpacing.Tight))
        }
        // 思考强度入口**永远显示**。
        //
        // ### 为什么不能只在「服务端声明了档位」时显示
        // 用 `model.supportedEfforts.isNotEmpty()` 当条件时，理由是
        // 「没声明说明这家不支持，放一个点了没用的入口会让人以为坏了」。
        // 但 OpenAI、DeepSeek 官方的 `/models` 只回 `{"id": ...}`，
        // **一个档位都不声明** —— 于是对话框永远打不开，用户报「模型无法选择思考强度」。
        // 而对话框本身早就准备好了兜底（没声明时列出完整档位表并提示可能 400），
        // 入口却被这条判断挡在外面，兜底代码根本执行不到。
        //
        // 所以入口常驻，靠标签区分状态：选过档位显示档位名，没选显示「不指定」。
        val effort = model.reasoningEffort
        Text(
            text =
                if (effort != null) {
                    effortLabel(effort)
                } else {
                    stringResource(R.string.ai_providers_reasoning_off)
                },
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (effort != null) FontWeight.SemiBold else FontWeight.Normal,
            color = if (effort != null) scheme.primary else scheme.onSurfaceVariant,
            modifier =
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(
                        if (effort != null) {
                            scheme.primary.copy(alpha = 0.12f)
                        } else {
                            scheme.surfaceVariant.copy(alpha = 0.6f)
                        },
                    ).clickable(onClick = onReasoning)
                    .padding(horizontal = 9.dp, vertical = PjmSpacing.Hair),
        )
    }
}

/** 思考强度的中文名 */
@Composable
internal fun effortLabel(effort: AiReasoningEffort): String =
    stringResource(
        when (effort) {
            AiReasoningEffort.NONE -> R.string.ai_reasoning_none
            AiReasoningEffort.LOW -> R.string.ai_reasoning_low
            AiReasoningEffort.MEDIUM -> R.string.ai_reasoning_medium
            AiReasoningEffort.HIGH -> R.string.ai_reasoning_high
            AiReasoningEffort.XHIGH -> R.string.ai_reasoning_xhigh
            AiReasoningEffort.MAX -> R.string.ai_reasoning_max
            AiReasoningEffort.ULTRA -> R.string.ai_reasoning_ultra
            AiReasoningEffort.ON -> R.string.ai_reasoning_on
            AiReasoningEffort.DEFAULT_TIER -> R.string.ai_reasoning_default
        },
    )
