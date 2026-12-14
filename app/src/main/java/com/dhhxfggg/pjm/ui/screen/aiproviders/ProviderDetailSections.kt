package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiBalanceQuery
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.ModelFetchResult
import com.dhhxfggg.pjm.domain.ai.isEmbeddingModelId
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.screen.SettingsBottomSpacer
import com.dhhxfggg.pjm.ui.screen.SettingsCategory
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

// ---------------------------------------------------------------------------
// 详情页
// ---------------------------------------------------------------------------

/**
 * 一份档案的详情页。
 *
 * ### 为什么改了就存，没有「保存」按钮
 * 这一页的每一项都是**独立决定**（名字、地址、用哪个模型、思考强度、Key）。
 * 用「保存 / 取消」把它们绑在一起反而制造问题：
 * 改了模型名又想放弃改地址，只能全部放弃。
 *
 * 而且这一页有几项**必须立刻生效**才能继续操作 ——
 * 比如改了地址要立刻重新识别模型，否则列表还是旧服务的模型。
 *
 * 例外是 Key：它是一个输入框，用「保存」按钮提交（输入到一半的半截 Key 不该落库）。
 *
 * ### 布局顺序 = 用户实际会走的顺序
 * 1. 基本信息（叫什么、地址）；
 * 2. 模型（自动识别出来的列表，点一下切换当前模型，右侧调思考强度）；
 * 3. 凭据（Key）；
 * 4. 操作（自检、启用停用、删除）。
 */
@Composable
internal fun ProviderDetailPage(
    profile: AiProviderProfile,
    isActive: Boolean,
    hasKey: Boolean,
    isDetecting: Boolean,
    detectFailure: ModelFetchResult?,
    isTesting: Boolean,
    onRename: (String) -> Unit,
    onChangeBaseUrl: (String) -> Unit,
    onDetect: () -> Unit,
    onPickModel: (String) -> Unit,
    /** 手动输入一个模型名（`/models` 识别不到时的唯一出路，见 [ManualModelDialog]） */
    onAddModel: (String) -> Unit,
    onReasoning: (String, AiReasoningEffort?) -> Unit,
    onSetActive: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onSaveKey: (String, (Boolean) -> Unit) -> Unit,
    onClearKey: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
    balance: AiBalanceQuery.Balance? = null,
    balanceLoading: Boolean = false,
    supportsBalance: Boolean = false,
    onRefreshBalance: () -> Unit = {},
) {
    var showKeyDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showModelDialog by remember { mutableStateOf(false) }
    var showReasoningSheet by remember { mutableStateOf<AiModelEntry?>(null) }
    // 回调里要用到的文案在组合期先取好（stringResource 只能在组合期调用）
    val keySavedMsg = stringResource(R.string.ai_key_saved)
    val keySaveFailedMsg = stringResource(R.string.ai_key_save_failed)

    // 不画顶栏：顶栏是设置页的（见 [AiProvidersNavState] 的注释）。
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = PjmSpacing.Hair),
    ) {
        BasicSection(
            profile = profile,
            onRename = onRename,
            onChangeBaseUrl = onChangeBaseUrl,
        )
        ModelsSection(
            profile = profile,
            isDetecting = isDetecting,
            detectFailure = detectFailure,
            hasKey = hasKey,
            onDetect = onDetect,
            onPickModel = onPickModel,
            onAddManualModel = { showModelDialog = true },
            onReasoning = { showReasoningSheet = it },
        )
        CredentialSection(
            profile = profile,
            hasKey = hasKey,
            balance = balance,
            balanceLoading = balanceLoading,
            supportsBalance = supportsBalance,
            onRefreshBalance = onRefreshBalance,
            onEditKey = { showKeyDialog = true },
        )
        ActionsSection(
            profile = profile,
            isActive = isActive,
            isTesting = isTesting,
            onSetActive = onSetActive,
            onToggleEnabled = onToggleEnabled,
            onTest = onTest,
            onDelete = { showDeleteConfirm = true },
        )
        SettingsBottomSpacer()
    }

    if (showKeyDialog) {
        ApiKeyDialog(
            profile = profile,
            hasKey = hasKey,
            onSave = { key ->
                showKeyDialog = false
                onSaveKey(key) { ok ->
                    if (ok) {
                        AppNoticeBus.success(title = keySavedMsg)
                    } else {
                        AppNoticeBus.warning(title = keySaveFailedMsg)
                    }
                }
            },
            onClear = {
                showKeyDialog = false
                onClearKey()
            },
            onDismiss = { showKeyDialog = false },
        )
    }

    if (showModelDialog) {
        ManualModelDialog(
            onSave = { name ->
                showModelDialog = false
                onAddModel(name)
            },
            onDismiss = { showModelDialog = false },
        )
    }

    showReasoningSheet?.let { model ->
        ReasoningDialog(
            model = model,
            onPick = { effort ->
                onReasoning(model.id, effort)
                showReasoningSheet = null
            },
            onDismiss = { showReasoningSheet = null },
        )
    }

    if (showDeleteConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = stringResource(R.string.ai_providers_delete_title),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.ai_providers_delete_confirm),
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showDeleteConfirm = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.ai_providers_delete_desc, profile.displayName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** 1. 基本信息：名字 + 地址 */
@Composable
private fun BasicSection(
    profile: AiProviderProfile,
    onRename: (String) -> Unit,
    onChangeBaseUrl: (String) -> Unit,
) {
    val iconPack = rememberIconPack()
    SettingsCategory(title = stringResource(R.string.ai_providers_section_basic)) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro)) {
            // 名字与地址都用**本地状态 + 手动提交**：
            // 每敲一个字符就写一次 DataStore，输入法联想时会把光标顶掉。
            var name by remember(profile.id, profile.name) { mutableStateOf(profile.name) }
            var baseUrl by remember(profile.id, profile.baseUrl) { mutableStateOf(profile.baseUrl) }
            PjmTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_providers_label_name),
                singleLine = true,
                trailingIcon = {
                    if (name != profile.name) {
                        PjmIconButton(
                            icon = iconPack.actionCheck,
                            contentDescription = stringResource(R.string.action_save),
                            onClick = { onRename(name.trim()) },
                        )
                    }
                },
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            PjmTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_label_base_url),
                supportingText = stringResource(R.string.ai_desc_base_url),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                trailingIcon = {
                    if (baseUrl.trim() != profile.baseUrl) {
                        PjmIconButton(
                            icon = iconPack.actionCheck,
                            contentDescription = stringResource(R.string.action_save),
                            onClick = { onChangeBaseUrl(baseUrl) },
                        )
                    }
                },
            )
        }
    }
}

/**
 * 2. 模型区：自动识别出来的列表。
 *
 * ### 这里就是「模型自动识别」的落地点
 * 不用手填模型名 —— 建档案时已经自动拉过一次，这里只是把结果摆出来。
 * 每个模型一行：
 *  - 左边点一下 → 切为当前模型（单选）；
 *  - 右边显示它当前的思考强度，点开可以改。
 *
 * ### 为什么思考强度不在每行都放一个下拉
 * 一屏十个模型就是十个下拉。改成**右侧一个小标签 + 点开弹窗选**，
 * 列表保持清爽，也不用担心每行的下拉浮层互相遮挡。
 *
 * ### 支持哪些档位是**服务端说的**
 * 网关类服务会在 `/models` 里声明每个模型支持哪些档位
 * （见 [com.dhhxfggg.pjm.domain.ai.AiDiscoveredModel]）。
 * 声明了就只让用户在声明的范围内选 —— 选一个它不支持的档位，
 * 服务端会直接 400，而报错信息看不出是档位问题。
 */
@Composable
private fun ModelsSection(
    profile: AiProviderProfile,
    isDetecting: Boolean,
    detectFailure: ModelFetchResult?,
    hasKey: Boolean,
    onDetect: () -> Unit,
    onPickModel: (String) -> Unit,
    onAddManualModel: () -> Unit,
    onReasoning: (AiModelEntry) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()

    // 列表里的模型是**服务端识别**来的，还是预设的出厂默认值？
    //
    // 需要 Key 的服务在没有 Key 的情况下不可能拉到模型 —— 这是一个持久事实，
    // 比「本次会话里识别失败过」可靠（后者切页面就忘了）。
    // 不需要 Key 的服务（本机 Ollama / LM Studio）不适用这条。
    val requiresKey = AiProviderPresets.byId(profile.presetId)?.requiresApiKey ?: true
    val modelsVerified = hasKey || !requiresKey
    val waitingForKey = requiresKey && !hasKey && !isDetecting

    // 只默认展开当前模型；其余收在「查看全部 N 个模型」后面。
    //
    // ### 为什么默认收起
    // 一个网关常有十几个模型。全铺出来时，
    // 首屏只剩「基本信息 + 模型列表」，而**凭据**和**操作**
    // （自检 / 设为当前 / 删除）被顶到两三屏之外 —— 用户根本找不到。
    // 那些操作才是这一页真正要做的事，模型列表是配置项。
    //
    // 所以：当前模型 + 切换入口在首屏，展开才看全表。
    var showAllModels by remember(profile.id) { mutableStateOf(false) }
    val hiddenCount = (profile.models.size - 1).coerceAtLeast(0)

    SettingsCategory(title = stringResource(R.string.ai_providers_section_models)) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text =
                        when {
                            isDetecting -> stringResource(R.string.ai_providers_detecting)
                            waitingForKey -> stringResource(R.string.ai_providers_waiting_for_key)
                            // 这个数量是不是**服务端识别**来的？
                            //
                            // 判据用 `requiresKey && !hasKey` 而不是「上次识别失败过」：
                            // 后者只在当前这次会话里有效，切页面/重启后状态就没了，
                            // 而「没保存 Key」是一个**持久事实** —— 需要 Key 的服务
                            // 在没有 Key 的情况下，服务端不可能给出过模型列表。
                            //
                            // 分不清这个区别的后果很具体：界面写「已自动识别 1 个模型」，
                            // 用户以为配好了，去聊天却 401 —— 那 1 个其实是预设出厂值。
                            !modelsVerified -> stringResource(R.string.ai_providers_preset_models, profile.models.size)
                            profile.models.isEmpty() -> stringResource(R.string.ai_providers_detect_failed)
                            else -> stringResource(R.string.ai_providers_detected, profile.models.size)
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (!isDetecting && detectFailure != null) {
                            scheme.error
                        } else if (waitingForKey) {
                            scheme.primary
                        } else {
                            scheme.onSurfaceVariant.copy(alpha = 0.8f)
                        },
                    modifier = Modifier.weight(1f),
                )
                if (isDetecting) {
                    PjmCircularProgress(size = 16.dp, strokeWidth = 1.8.dp)
                } else {
                    // 弱化档：左侧只是灰色状态小字，不是另一个操作；
                    // 文字本身有主色 + 图标 + 字重差，已经足够区别于说明文字。
                    TextActionButton(
                        text =
                            stringResource(
                                if (profile.models.isEmpty() || !modelsVerified) {
                                    R.string.ai_providers_retry_detect
                                } else {
                                    R.string.ai_providers_fetch_models
                                },
                            ),
                        icon = iconPack.actionListPlus,
                        onClick = onDetect,
                        enabled = profile.baseUrl.isNotBlank() && !waitingForKey,
                    )
                }
            }

            if (profile.models.isNotEmpty()) {
                // 当前模型永远排在第一个，一眼能看到「现在用的是哪个」
                val current = profile.models.firstOrNull { it.id == profile.currentModelId }
                if (current != null) {
                    ModelRow(
                        model = current,
                        selected = true,
                        onClick = {},
                        onReasoning = { onReasoning(current) },
                    )
                }
                if (hiddenCount > 0) {
                    // 弱化档：它夹在模型行之间，而模型行本身无边框、整行可点，
                    // 这里还带 chevron —— 外围已经充分说明「能展开」。
                    // 套描边会让这一行比它上下所有真实条目都更抢眼，正好主次颠倒。
                    TextActionButton(
                        text =
                            stringResource(
                                if (showAllModels) {
                                    R.string.ai_providers_hide_models
                                } else {
                                    R.string.ai_providers_show_models
                                },
                                hiddenCount,
                            ),
                        icon = if (showAllModels) iconPack.actionChevronDown else iconPack.actionChevron,
                        onClick = { showAllModels = !showAllModels },
                        modifier = Modifier.padding(start = PjmSpacing.Micro),
                    )
                    if (showAllModels) {
                        profile.models
                            .filter { it.id != profile.currentModelId }
                            .forEach { model ->
                                ModelRow(
                                    model = model,
                                    selected = false,
                                    // 点一下就是「换成这个」——顺手把列表收回，
                                    // 用户看到的是菜单收起、上面那一条已经变成新模型
                                    onClick = {
                                        onPickModel(model.id)
                                        showAllModels = false
                                    },
                                    onReasoning = { onReasoning(model) },
                                )
                            }
                    }
                }
                Text(
                    text = stringResource(R.string.ai_providers_reasoning_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(start = PjmSpacing.Hair, end = PjmSpacing.Hair, top = PjmSpacing.Tight, bottom = PjmSpacing.Hair),
                )
                if (profile.models.any { isEmbeddingModelId(it.id) }) {
                    Text(
                        text = stringResource(R.string.ai_providers_embedding_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.padding(start = PjmSpacing.Hair, end = PjmSpacing.Hair, bottom = PjmSpacing.Hair),
                    )
                }
            } else if (!isDetecting) {
                // 说清**为什么**没识别出来：笼统的「请检查地址或 Key」
                // 会让刚填完 Key 的人怀疑自己填错了（真正原因常是 HTTP 401，
                // 而那时 Key 根本没保存成功过）。分类之后提示是可执行的。
                Text(
                    text = detectFailureHint(detectFailure),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.padding(start = PjmSpacing.Hair, end = PjmSpacing.Hair, top = PjmSpacing.Hair, bottom = PjmSpacing.Hair),
                )
                // 手动输入模型名。列表为空时它**是唯一出路**：
                // 「自定义」预设没有出厂模型，网关又不给 /models 的话，
                // 没有这一行就永远选不到模型（「设为当前使用」一直是灰的）。
                TextActionButton(
                    text = stringResource(R.string.ai_providers_add_model_manual),
                    icon = iconPack.actionPlus,
                    onClick = onAddManualModel,
                    modifier = Modifier.padding(top = PjmSpacing.Micro),
                )
            }
        }
    }
}

/** 3. 凭据：API Key */
@Composable
private fun CredentialSection(
    profile: AiProviderProfile,
    hasKey: Boolean,
    onEditKey: () -> Unit,
    balance: AiBalanceQuery.Balance?,
    balanceLoading: Boolean,
    supportsBalance: Boolean,
    onRefreshBalance: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    val needsKey = AiProviderPresets.byId(profile.presetId)?.requiresApiKey ?: true
    SettingsCategory(title = stringResource(R.string.ai_providers_section_key)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(AppShapes.item)
                    .clickable(onClick = onEditKey)
                    .padding(horizontal = PjmSpacing.Normal, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = iconPack.setKey,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(PjmIconSize.Row),
            )
            Spacer(Modifier.width(PjmSpacing.Normal))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.ai_label_api_key),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface,
                )
                Text(
                    text =
                        when {
                            hasKey -> stringResource(R.string.ai_providers_key_set)
                            needsKey -> stringResource(R.string.ai_providers_key_unset)
                            else -> stringResource(R.string.ai_providers_no_key_needed)
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (needsKey && !hasKey) scheme.error else scheme.onSurfaceVariant,
                )
            }
            // 整行已经是 clickable(onClick = onEditKey)，这里再放一个绑同一动作的按钮
            // 会产生两个无障碍节点做同一件事：读屏把「更换 API Key」播报两遍，
            // 行高还被按钮的内缩撑大。用箭头表示「这行能进去」就够了。
            Icon(
                imageVector = iconPack.actionChevron,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp),
            )
        }
        // 余额：只有服务端真的提供这个接口时才显示（见 AiBalanceQuery）。
        // 不假装支持 —— 查不到的余额不显示，比显示一个猜的数字好。
        if (supportsBalance) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(AppShapes.item)
                        .clickable(enabled = hasKey && !balanceLoading, onClick = onRefreshBalance)
                        .padding(horizontal = PjmSpacing.Normal, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = iconPack.setStorage,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(PjmIconSize.Row),
                )
                Spacer(Modifier.width(PjmSpacing.Normal))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.ai_label_balance),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                    Text(
                        text =
                            when {
                                balanceLoading -> stringResource(R.string.ai_balance_loading)
                                balance != null -> balance.summary
                                !hasKey -> stringResource(R.string.ai_balance_need_key)
                                else -> stringResource(R.string.ai_balance_tap)
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color =
                            if (balance != null && !balance.available) {
                                scheme.error
                            } else {
                                scheme.onSurfaceVariant
                            },
                    )
                }
                if (balanceLoading) {
                    PjmCircularProgress(size = 16.dp, strokeWidth = PjmStroke.Emphasis)
                }
            }
        }
    }
}
