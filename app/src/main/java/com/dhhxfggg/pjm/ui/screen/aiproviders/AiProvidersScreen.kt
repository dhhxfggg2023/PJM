package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.screen.SettingsBottomSpacer
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiProvidersViewModel
import com.dhhxfggg.pjm.ui.viewmodel.refreshPluginCredits
import com.dhhxfggg.pjm.ui.viewmodel.removePluginAccount
import com.dhhxfggg.pjm.ui.viewmodel.selectPluginAccount

/**
 * 模型服务页的**层内导航状态**，由设置页持有。
 *
 * ### 为什么状态要放在父级
 * 设置页的顶栏是它自己的（返回箭头 + 标题）。如果本页再画一个顶栏，
 * 屏幕上就会出现**两个返回箭头**（一个退出本页、一个退出设置页），
 * 用户完全不知道该点哪个。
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
 * 把编辑放在弹窗里有两个真问题：
 *
 *  1. **放不下**。弹窗宽 340dp、正文限高 420dp，而这里要放
 *     「地址 + 模型列表 + 每个模型的思考强度」。模型一多就要在弹窗里滚，
 *     滚到下面既看不到地址、也看不到保存按钮 —— 用户不知道自己在改哪一份。
 *  2. **下拉点不开**。弹窗自己是一个 Window，在它上面再弹一层
 *     `ExposedDropdownMenu` 时位置与命中区会错乱
 *     （模型拉到了，但下拉完全没反应）。
 *
 * 改成整页后，模型列表就是页面自己的 `LazyColumn` —— 看得见、点得准。
 *
 * ### 视觉语言与设置页一致
 * 本页是设置页的第二层，不能做成一张**纯白列表**：没有卡片、没有分组底，
 * 和旁边的「设置 / AI 助手」页放在一起会像是另一个应用里的页面。
 * 所以两层都用 [com.dhhxfggg.pjm.ui.screen.SettingsCategory] 的卡片，同一套圆角、同一套半透明表面、
 * 同一套 12dp 内缩 —— 从设置列表点进来不会有「换了个 App」的错觉。
 *
 * ### 三条设计原则
 *  1. **预设 → 档案**：预设是模板，档案是用户配好的一份；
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
    // 插件页的「在模型服务中使用」会在 ViewModel 之外新建/复用档案（PjmPluginManager.ensureProfile）。
    // 本页与插件页共用一个 Activity 级 ViewModel，离开再回到本页时必须重读档案列表，
    // 否则删除插件服务后重建的新档案不在旧快照里，点进去只会停在列表页。
    // 每次回到本页/切回前台都重读档案列表：层内页面一直留在组合中，LaunchedEffect(Unit) 只跑首次。
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    // 详情页始终读「列表里那一份的最新值」：用快照的话，
    // 改完名字返回列表再点进来会看到旧名字。
    val detail = navState.detailId?.let { state.profileOf(it) }
    // 顶栏标题跟着档案名走（重命名后也会更新）
    LaunchedEffect(detail?.displayName) {
        navState.detailTitle = detail?.displayName
    }

    if (detail != null) {
        // 插件档案：进入详情时查询登录状态；普通档案不走这里。
        if (detail.isPluginProfile) {
            LaunchedEffect(detail.id) { viewModel.refreshPluginAuth(detail.id) }
        }
        ProviderDetailPage(
            profile = detail,
            isActive = detail.id == state.activeId,
            hasKey = state.hasKeyOf[detail.id] == true,
            isDetecting = state.detectingFor == detail.id,
            // 失败提示只属于触发它的那份档案：别的档案不该显示上一次的失败。
            detectFailure = state.detectFailure.takeIf { state.detectFailureFor == detail.id },
            isTesting = state.testingId == detail.id,
            onRename = { viewModel.rename(detail.id, it) },
            onChangeBaseUrl = { viewModel.changeBaseUrl(detail.id, it) },
            onDetect = { viewModel.detectModels(detail) },
            onPickModel = { viewModel.setCurrentModel(detail.id, it) },
            onAddModel = { viewModel.addManualModel(detail.id, it) },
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
            // 余额只对真的提供接口的服务显示（当前是 DeepSeek），见 AiBalanceQuery
            supportsBalance = viewModel.supportsBalance(detail),
            balance = state.balanceOf[detail.id],
            balanceLoading = state.balanceLoadingFor == detail.id,
            onRefreshBalance = { viewModel.refreshBalance(detail) },
            pluginAuth = if (detail.isPluginProfile) state.pluginAuth else null,
            pendingDeviceAuth = if (detail.isPluginProfile) state.pendingDeviceAuth else null,
            onPluginLogin = { viewModel.beginPluginLogin(detail.id) },
            onPluginCancelLogin = { viewModel.cancelPluginLogin() },
            onPluginLogout = { viewModel.logoutPlugin(detail.id) },
            onPluginRefreshModels = { viewModel.detectModels(detail) },
            pluginAccounts = if (detail.isPluginProfile) state.pluginAccounts else emptyList(),
            pluginActiveId = state.pluginActiveId,
            pluginAccountError = if (detail.isPluginProfile) state.pluginAccountError else null,
            pluginAuthError = if (detail.isPluginProfile) state.pluginAuthError else null,
            onSelectPluginAccount = { viewModel.selectPluginAccount(detail.id, it) },
            onRemovePluginAccount = { viewModel.removePluginAccount(detail.id, it) },
            pluginCredits = if (detail.isPluginProfile) state.pluginCredits else null,
            pluginCreditsError = if (detail.isPluginProfile) state.pluginCreditsError else null,
            onRefreshPluginCredits = { viewModel.refreshPluginCredits(detail.id) },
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
                viewModel.addFromPreset(preset) { id -> navState.detailId = id }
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
internal fun ProviderListPage(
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
            Box(modifier = Modifier.fillMaxWidth().weight(1f).padding(PjmSpacing.ScreenGutter)) {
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
            contentPadding = PaddingValues(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Small),
            verticalArrangement = Arrangement.spacedBy(PjmSpacing.Compact),
        ) {
            items(profiles, key = { it.id }) { profile ->
                // 回调参数按 profile.id `remember`（O11）。
                //
                // 直接写 `onClick = { onOpen(profile) }` 时，每次组合都会新建一个 lambda
                // 实例，而 lambda 的相等性判的是**实例**而非捕获值 —— ProviderCard 因此
                // 永远判成「参数变了」，列表里每一行都会跟着任何一次重组重画。
                // 现在捕获的是稳定字符串 id，同一份档案的回调在整个列表生命周期里
                // 只有一份，行可以真正跳过重组。
                // rememberUpdatedState 保证回调实例不变的同时，读到的仍是最新 profile / lambda（O11）
                val latestProfile by rememberUpdatedState(profile)
                val latestOnOpen by rememberUpdatedState(onOpen)
                val latestOnSetActive by rememberUpdatedState(onSetActive)
                val onClick = remember { { latestOnOpen(latestProfile) } }
                val onSetActive = remember { { latestOnSetActive(latestProfile) } }
                ProviderCard(
                    profile = profile,
                    isActive = profile.id == activeId,
                    hasKey = hasKeyOf[profile.id] == true,
                    onClick = onClick,
                    onSetActive = onSetActive,
                )
            }
            item(key = "add") {
                // 添加入口放在列表**末尾**：配好一份之后，下一步通常就是再配一份，
                // 手指正好停在这一带；而顶栏右侧的按钮在长列表滚到底时够不着。
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = PjmSpacing.Hair),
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
