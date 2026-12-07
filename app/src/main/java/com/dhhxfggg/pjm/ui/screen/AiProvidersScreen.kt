package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderPreset
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderTester
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.ModelFetchResult
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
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
import com.dhhxfggg.pjm.ui.viewmodel.AiProvidersViewModel
import kotlin.math.absoluteValue

/**
 * 模型服务页的**层内导航状态**，由设置页持有。
 *
 * ### 为什么状态要放在父级
 * 设置页的顶栏是它自己的（返回箭头 + 标题）。如果本页再画一个顶栏，
 * 屏幕上就会出现**两个返回箭头**（一个退出本页、一个退出设置页），
 * 用户完全不知道该点哪个 —— 实测就是这个样子。
 *
 * 所以本页不画顶栏，而是把「现在打开了哪一份档案」交给父级：
 * 顶栏标题跟着变成档案名，返回键先退出详情、再退出本页。
 *
 * @property detailId 当前打开的档案 id；null 表示在列表层
 * @property detailTitle 详情页的标题（档案名），供顶栏显示
 */
internal class AiProvidersNavState {
    var detailId by mutableStateOf<String?>(null)
    var detailTitle by mutableStateOf<String?>(null)

    /** 返回上一层；返回 true 表示「已处理」，父级不必再退出本页 */
    fun goBack(): Boolean {
        if (detailId == null) return false
        detailId = null
        detailTitle = null
        return true
    }
}

/**
 * 模型服务页：管理多份「档案」。
 *
 * ### 两层结构
 *  - **列表页**（[ProviderListPage]）：有哪些服务、哪个在用 → 点一行进详情；
 *  - **详情页**（[ProviderDetailPage]）：一个服务里**所有**东西都在这里 ——
 *    名字、地址、模型列表、每个模型的思考强度、API Key、自检、删除。
 *
 * ### 为什么详情是整页而不是弹窗
 * 上一版把编辑放在弹窗里，实测有两个真问题：
 *
 *  1. **放不下**。弹窗宽 340dp、正文限高 420dp，而这里要放
 *     「地址 + 模型列表 + 每个模型的思考强度」。模型一多就要在弹窗里滚，
 *     滚到下面既看不到地址、也看不到保存按钮 —— 用户不知道自己在改哪一份。
 *  2. **下拉点不开**。弹窗自己是一个 Window，在它上面再弹一层
 *     `ExposedDropdownMenu` 时位置与命中区会错乱（上一版实机复现过：
 *     拉到了模型，但下拉完全没反应）。
 *
 * 改成整页后，模型列表就是页面自己的 `LazyColumn` —— 看得见、点得准。
 *
 * ### 视觉语言与设置页一致
 * 本页是设置页的第二层，但它原先是一张**纯白列表**：没有卡片、没有分组底，
 * 和旁边的「设置 / AI 助手」页放在一起像是另一个应用里的页面。
 * 现在两层都用 [SettingsCategory] 的卡片，同一套圆角、同一套半透明表面、
 * 同一套 12dp 内缩 —— 从设置列表点进来不会有「换了个 App」的错觉。
 *
 * ### 借鉴 AstrBot 的三点
 *  1. **预设（source）→ 实例（provider）**：预设是模板，实例是用户配好的一份；
 *  2. **当前使用是一个「指针」**，切换不丢任何配置；
 *  3. **模型从服务端拉**（`GET /models`），不让用户手填 ——
 *     并且**自动识别后自动选中**真实存在的那个。
 */
@Composable
internal fun AiProvidersScreen(
    navState: AiProvidersNavState,
    viewModel: AiProvidersViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showPresetPicker by remember { mutableStateOf(false) }

    // 详情页始终读「列表里那一份的最新值」：用快照的话，
    // 改完名字返回列表再点进来会看到旧名字。
    val detail = navState.detailId?.let { state.profileOf(it) }
    // 顶栏标题跟着档案名走（重命名后也会更新）
    LaunchedEffect(detail?.displayName) {
        navState.detailTitle = detail?.displayName
    }

    if (detail != null) {
        ProviderDetailPage(
            profile = detail,
            isActive = detail.id == state.activeId,
            hasKey = state.hasKeyOf[detail.id] == true,
            isDetecting = state.detectingFor == detail.id,
            detectFailure = state.detectFailure,
            isTesting = state.testingId == detail.id,
            onRename = { viewModel.rename(detail.id, it) },
            onChangeBaseUrl = { viewModel.changeBaseUrl(detail.id, it) },
            onDetect = { viewModel.detectModels(detail) },
            onPickModel = { viewModel.setCurrentModel(detail.id, it) },
            onReasoning = { modelId, effort -> viewModel.setReasoningEffort(detail.id, modelId, effort) },
            onSetActive = { viewModel.setActive(detail.id) },
            onToggleEnabled = { viewModel.setEnabled(detail.id, it) },
            onSaveKey = { key, done -> viewModel.saveApiKey(detail.id, key, done) },
            onClearKey = { viewModel.clearApiKey(detail.id) },
            onTest = { viewModel.testConnection(detail) },
            onDelete = {
                viewModel.delete(detail.id)
                navState.goBack()
            },
        )
    } else {
        ProviderListPage(
            profiles = state.profiles,
            activeId = state.activeId,
            hasKeyOf = state.hasKeyOf,
            onAdd = { showPresetPicker = true },
            onOpen = { navState.detailId = it.id },
            onSetActive = { viewModel.setActive(it.id) },
        )
    }

    if (showPresetPicker) {
        PresetPickerDialog(
            presets = AiProvidersViewModel.presets,
            onPick = { preset ->
                showPresetPicker = false
                viewModel.addFromPreset(preset)
            },
            onDismiss = { showPresetPicker = false },
        )
    }

    // ---- 连通性自检结果 ----
    state.testResult?.let { result ->
        TestResultDialog(result = result, onDismiss = { viewModel.clearTestResult() })
    }
}

// ---------------------------------------------------------------------------
// 列表页
// ---------------------------------------------------------------------------

/**
 * 档案列表页。
 *
 * 每个服务是一张**卡片**而不是分隔线之间的一行 —— 与主页分类卡、设置项统一。
 * 卡片里回答三个问题：**叫什么、用哪个模型、是不是当前使用的**。
 * 「已停用」「缺 Key」这类异常状态直接写在卡内小字上 ——
 * 让用户在列表上就看出哪份配好了、哪份还差东西，不用逐个点进去检查。
 */
@Composable
private fun ProviderListPage(
    profiles: List<AiProviderProfile>,
    activeId: String?,
    hasKeyOf: Map<String, Boolean>,
    onAdd: () -> Unit,
    onOpen: (AiProviderProfile) -> Unit,
    onSetActive: (AiProviderProfile) -> Unit,
) {
    val iconPack = rememberIconPack()

    Column(modifier = Modifier.fillMaxSize()) {
        if (profiles.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f).padding(16.dp)) {
                PjmEmptyState(
                    icon = iconPack.setAi,
                    title = stringResource(R.string.ai_providers_empty_title),
                    description = stringResource(R.string.ai_providers_empty_desc),
                    actionLabel = stringResource(R.string.ai_providers_add),
                    actionIcon = iconPack.actionImport,
                    onAction = onAdd,
                )
            }
            SettingsBottomSpacer()
            return@Column
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(profiles, key = { it.id }) { profile ->
                ProviderCard(
                    profile = profile,
                    isActive = profile.id == activeId,
                    hasKey = hasKeyOf[profile.id] == true,
                    onClick = { onOpen(profile) },
                    onSetActive = { onSetActive(profile) },
                )
            }
            item(key = "add") {
                // 添加入口放在列表**末尾**：配好一份之后，下一步通常就是再配一份，
                // 手指正好停在这一带；而顶栏右侧的按钮在长列表滚到底时够不着。
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    // 独立浮在列表末尾，需要可见的控件外形才看得出是可点入口。
                    // 用淡主色底而不是描边：底块已足够标识控件，浅底上画线只会突兀。
                    TonalActionButton(
                        text = stringResource(R.string.ai_providers_add),
                        icon = iconPack.actionImport,
                        onClick = onAdd,
                    )
                }
            }
        }
        SettingsBottomSpacer()
    }
}

/** 一个服务在列表里的卡片 */
@Composable
private fun ProviderCard(
    profile: AiProviderProfile,
    isActive: Boolean,
    hasKey: Boolean,
    onClick: () -> Unit,
    onSetActive: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    val needsKey = AiProviderPresets.byId(profile.presetId)?.requiresApiKey ?: true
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
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 13.dp, bottom = 13.dp),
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
                    if (isActive) {
                        Spacer(Modifier.width(8.dp))
                        Badge(stringResource(R.string.ai_providers_in_use), scheme.primary)
                    }
                    if (!profile.enabled) {
                        Spacer(Modifier.width(8.dp))
                        Badge(stringResource(R.string.ai_providers_disabled), scheme.onSurfaceVariant)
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
                    text = profile.baseUrl.ifBlank { stringResource(R.string.ai_providers_no_url) },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.62f * alpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                rowWarning(profile, needsKey, hasKey)?.let {
                    Spacer(Modifier.height(4.dp))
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
    Box(
        modifier =
            Modifier
                .size(PjmSpacing.IconBox)
                .clip(RoundedCornerShape(13.dp))
                .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.70f)))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = rememberIconPack().setAi,
            contentDescription = null,
            tint = iconTintOnBlock(color),
            modifier = Modifier.size(21.dp),
        )
    }
}

/**
 * 一行里要提示的异常状态；没有就返回 null。
 *
 * ### 为什么这里**不再**重复副标题已有的信息
 * 这张卡已经有「模型名」「地址」两条副标题，没设时它们自己会说
 * 「未设置模型名」「未设置服务地址」。再在下面补一条同样的红字，
 * 屏幕上就是同一句话说两遍 —— 实测自定义档案那一行就是这样，
 * 看起来像界面坏了。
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
                .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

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
private fun ProviderDetailPage(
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
    onReasoning: (String, AiReasoningEffort?) -> Unit,
    onSetActive: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onSaveKey: (String, (Boolean) -> Unit) -> Unit,
    onClearKey: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    var showKeyDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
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
                .padding(top = 4.dp),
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
            onReasoning = { showReasoningSheet = it },
        )
        CredentialSection(
            profile = profile,
            hasKey = hasKey,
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
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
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
            Spacer(Modifier.height(10.dp))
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

    // 只默认展开当前模型；其余收在「查看全部 N 个模型」后面。
    //
    // ### 为什么默认收起
    // 一个网关常有十几个模型（实测 11 个）。全铺出来时，
    // 首屏只剩「基本信息 + 模型列表」，而**凭据**和**操作**
    // （自检 / 设为当前 / 删除）被顶到两三屏之外 —— 用户根本找不到。
    // 那些操作才是这一页真正要做的事，模型列表是配置项。
    //
    // 现在：当前模型 + 切换入口在首屏，展开才看全表。
    var showAllModels by remember(profile.id) { mutableStateOf(false) }
    val hiddenCount = (profile.models.size - 1).coerceAtLeast(0)

    SettingsCategory(title = stringResource(R.string.ai_providers_section_models)) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text =
                        when {
                            isDetecting -> stringResource(R.string.ai_providers_detecting)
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
                        if (!isDetecting && (detectFailure != null || !modelsVerified)) {
                            scheme.error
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
                        enabled = profile.baseUrl.isNotBlank(),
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
                        modifier = Modifier.padding(start = 2.dp),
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
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 4.dp),
                )
            } else if (!isDetecting) {
                // 说清**为什么**没识别出来：笼统的「请检查地址或 Key」
                // 会让刚填完 Key 的人怀疑自己填错了（实测日志里真正原因是 HTTP 401，
                // 而那时 Key 根本没保存成功过）。分类之后提示是可执行的。
                Text(
                    text = detectFailureHint(detectFailure),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                )
            }
        }
    }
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
private fun detectFailureHint(failure: ModelFetchResult?): String =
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
private fun ModelRow(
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
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected) scheme.primary.copy(alpha = 0.08f) else Color.Transparent)
                .clickable(enabled = !selected, onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (selected) iconPack.actionRadioChecked else iconPack.actionTag,
            contentDescription = null,
            tint = if (selected) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(19.dp),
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
        // 只有服务端声明了档位的模型才显示这个入口 ——
        // 声明都没有（OpenAI 官方就只回 id），说明这家不支持按档位调，
        // 放一个点了没用的入口只会让人以为坏了。
        if (model.supportedEfforts.isNotEmpty()) {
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
                        .padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }
    }
}

/** 3. 凭据：API Key */
@Composable
private fun CredentialSection(
    profile: AiProviderProfile,
    hasKey: Boolean,
    onEditKey: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    val needsKey = AiProviderPresets.byId(profile.presetId)?.requiresApiKey ?: true
    SettingsCategory(title = stringResource(R.string.ai_providers_section_key)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onEditKey)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = iconPack.setKey,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(12.dp))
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
    }
}

/** 4. 操作：设为当前 / 启用停用 / 自检 / 删除 */
@Composable
private fun ActionsSection(
    profile: AiProviderProfile,
    isActive: Boolean,
    isTesting: Boolean,
    onSetActive: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    SettingsCategory(title = stringResource(R.string.ai_providers_section_actions)) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
            // 「设为当前」：已经是当前时不给入口 —— 点了什么都不会变的按钮
            // 比没有按钮更让人困惑。
            if (!isActive) {
                PrimaryActionButton(
                    text = stringResource(R.string.ai_providers_switch_confirm),
                    icon = iconPack.actionCheck,
                    onClick = onSetActive,
                    enabled = profile.enabled && profile.isComplete,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
            }
            ActionRow(
                icon = iconPack.actionTestTube,
                title = stringResource(R.string.ai_providers_test),
                onClick = onTest,
                enabled = !isTesting && profile.isComplete,
                trailing = isTesting,
            )
            ActionRow(
                icon = iconPack.setAi,
                title = stringResource(R.string.ai_providers_enable),
                onClick = { onToggleEnabled(!profile.enabled) },
                trailingSwitch = profile.enabled,
                onSwitchChange = onToggleEnabled,
            )
            PjmDivider(modifier = Modifier.padding(vertical = 6.dp))
            ActionRow(
                icon = iconPack.actionDelete,
                title = stringResource(R.string.ai_providers_delete),
                onClick = onDelete,
                danger = true,
            )
        }
    }
}

/**
 * 详情页里的一个操作行。
 *
 * 统一成「图标 + 标题 + 右侧状态」，让四个操作**看起来是同一类东西**。
 * 用整行可点而不是四个不同颜色的按钮：这一区里「删除」和「自检」
 * 视觉权重应当接近，用按钮样式会让人以为删除也是常规操作。
 */
@Composable
private fun ActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    danger: Boolean = false,
    trailing: Boolean = false,
    trailingSwitch: Boolean? = null,
    onSwitchChange: ((Boolean) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val tint = if (danger) scheme.error else scheme.onSurfaceVariant
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = enabled && trailingSwitch == null, onClick = onClick)
                .padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) tint else tint.copy(alpha = 0.4f),
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(13.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color =
                when {
                    !enabled -> scheme.onSurface.copy(alpha = 0.4f)
                    danger -> scheme.error
                    else -> scheme.onSurface
                },
            modifier = Modifier.weight(1f),
        )
        when {
            trailingSwitch != null ->
                // 这是 SettingsButton 行尾的内嵌开关，不是独立设置行 ——
                // `SettingsSwitch` 是一整行（自带图标+标题+描述），套进来会变成
                // 「行中行」。但配色必须与 SettingsSwitch 用同一套，
                // 否则同一个应用里两种开关长相不同。
                PjmSwitch(
                    checked = trailingSwitch,
                    onCheckedChange = onSwitchChange,
                    enabled = enabled,
                )
            trailing -> PjmCircularProgress(size = 16.dp, strokeWidth = 1.8.dp)
            else ->
                Icon(
                    imageVector = rememberIconPack().actionChevron,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(16.dp),
                )
        }
    }
}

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
private fun ReasoningDialog(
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
                items(model.supportedEfforts, key = { it.wire }) { effort ->
                    ReasoningOption(
                        label = effortLabel(effort),
                        selected = model.reasoningEffort == effort,
                        onClick = { onPick(effort) },
                    )
                }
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
private fun PresetPickerDialog(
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
private fun ApiKeyDialog(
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
private fun TestResultDialog(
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

/** 思考强度的中文名 */
@Composable
private fun effortLabel(effort: AiReasoningEffort): String =
    stringResource(
        when (effort) {
            AiReasoningEffort.NONE -> R.string.ai_reasoning_none
            AiReasoningEffort.LOW -> R.string.ai_reasoning_low
            AiReasoningEffort.MEDIUM -> R.string.ai_reasoning_medium
            AiReasoningEffort.HIGH -> R.string.ai_reasoning_high
            AiReasoningEffort.XHIGH -> R.string.ai_reasoning_xhigh
            AiReasoningEffort.MAX -> R.string.ai_reasoning_max
            AiReasoningEffort.ULTRA -> R.string.ai_reasoning_ultra
        },
    )
