package com.dhhxfggg.pjm.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.domain.ai.AiBalanceQuery
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import com.dhhxfggg.pjm.domain.ai.AiDiscoveredModel
import com.dhhxfggg.pjm.domain.ai.AiModelCatalog
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiProviderPreset
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiProviderTester
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.ModelFetchResult
import com.dhhxfggg.pjm.domain.ai.isChatModelId
import com.dhhxfggg.pjm.domain.plugin.ModelRefresh
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/**
 * 模型服务页的状态层。
 *
 * ### 页面结构：「预设」与「档案」两层
 *  - **预设**（[AiProviderPreset]）= 模板，一份出厂默认配置；
 *  - **档案**（[AiProviderProfile]）= 实例，用户在模板基础上配好的一份。
 *
 * ### 模型名一律**自动识别**，不靠用户填
 * 预设里的模型名只是「出厂默认」，服务商随时会改（DeepSeek 就换过一轮，
 * 本机 Ollama 更是每个人装的都不一样）。
 * 所以新建档案后**立刻**拉一次 `GET /models`：
 *  - 拉到了 → 用真实列表覆盖，并自动选中第一个（除非原来的模型确实在列表里）；
 *  - 拉不到 → 保留预设值，界面提示可手改。
 *
 * 拉失败不阻断任何操作：模型列表是便利功能，不是功能本身。
 */
@HiltViewModel
class AiProvidersViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val providerStore: AiProviderStore,
        private val modelCatalog: AiModelCatalog,
        private val tester: AiProviderTester,
        private val balanceQuery: AiBalanceQuery,
        private val pluginManager: PjmPluginManager,
    ) : ViewModel() {
        private val _state = MutableStateFlow(AiProvidersUiState())
        val state: StateFlow<AiProvidersUiState> = _state.asStateFlow()

        init {
            refresh()
        }

        /** 重新读档案列表与当前选中项 */
        fun refresh() {
            viewModelScope.launch { refreshNow() }
        }

        /** [refresh] 的挂起版本：新建档案后要先等列表里出现它，再打开详情 */
        private suspend fun refreshNow() {
            val profiles = providerStore.load()
            val activeId = providerStore.loadActiveId()
            // hasKeyForProfile 会解密 AndroidKeyStore；档案多时不能放在主线程扫一遍。
            val hasKeyOf =
                withContext(Dispatchers.IO) {
                    profiles.associate { profile ->
                        profile.id to if (profile.isPluginProfile) false else AiCredentialStore.hasKeyForProfile(context.applicationContext, profile.id)
                    }
                }
            _state.update {
                it.copy(
                    profiles = profiles,
                    activeId = activeId,
                    hasKeyOf = hasKeyOf,
                    loaded = true,
                )
            }
        }

        /**
         * 查一份档案的账户余额。
         *
         * ### 为什么要用户主动点
         * 余额是附加信息，不是聊天必需的。自动查会在每次进详情页时多发一个请求，
         * 而多数服务根本不支持这个接口 —— 每次都试一遍纯属浪费。
         * 所以只在「支持的服务」上给一个按钮，用户想知道才点。
         *
         * ### 失败不弹错误
         * 网络不通、Key 过期、服务端改接口都会拿不到余额，这里只是不显示。
         * 余额拿不到不影响聊天，弹一个错误框反而让用户以为配置坏了。
         */
        fun refreshBalance(profile: AiProviderProfile) {
            if (!balanceQuery.supports(profile.presetId)) return
            viewModelScope.launch {
                _state.update { it.copy(balanceLoadingFor = profile.id) }
                val key = AiCredentialStore.loadForProfile(context.applicationContext, profile.id)
                val balance =
                    if (key.isNullOrBlank()) {
                        null
                    } else {
                        balanceQuery.fetch(profile.baseUrl, key)
                    }
                _state.update {
                    it.copy(
                        balanceLoadingFor = null,
                        balanceOf = if (balance == null) it.balanceOf - profile.id else it.balanceOf + (profile.id to balance),
                    )
                }
            }
        }

        /** 这个档案的服务是否支持查余额（界面据此决定要不要显示那一行） */
        fun supportsBalance(profile: AiProviderProfile): Boolean = balanceQuery.supports(profile.presetId)

        /**
         * 从预设新建一份档案，并**立刻自动识别模型**。
         *
         * 自动识别是建完就跑的：用户点「本机 Ollama」之后什么都不用做，
         * 档案里就是他那台机器上真实装着的模型。
         * 让用户再点一次「拉取模型列表」才知道自己装了什么，是多余的步骤。
         *
         * 第一份档案自动设为当前 —— 用户刚配好就希望它生效。
         *
         * @param onCreated 新档案写进 state 后回调其 id；界面用它直接打开详情，
         *   而不是把用户丢回列表再让他点一次。
         */
        fun addFromPreset(
            preset: AiProviderPreset,
            onCreated: (String) -> Unit = {},
        ) {
            viewModelScope.launch {
                val profile = preset.toProfile(UUID.randomUUID().toString())
                providerStore.add(profile)
                if (providerStore.loadActiveId() == null) {
                    providerStore.setActive(profile.id)
                }
                // 先把新档案放进 state，再让界面切到详情页；否则详情页会先看到 null，
                // 闪一下列表，用户会以为「选完就退回去了」。
                refreshNow()
                onCreated(profile.id)
                // 需要 Key 的新档案刚刚创建，Key 必然为空。此时先不拉 /models：
                // 请求只会 401，详情页还会先显示一次「识别失败」，用户却还没机会填 Key。
                // 保存 Key 时 saveApiKey() 会重新识别，那一次才是有效的。
                if (profile.baseUrl.isNotBlank() && !preset.requiresApiKey) {
                    detectModels(profile, applyToStore = true)
                }
            }
        }

        /**
         * 自动识别模型：拉服务端的列表，并用它替换档案里的模型。
         *
         * ### 选中规则
         *  1. 原来的模型**真的在**列表里 → 不动它（用户的选择优先）；
         *  2. 不在 → 自动挑一个能被**聊天**用的模型（见 [isChatModelId]）。
         *     这一步是关键：预设给的默认模型名多半已经过时，
         *     不换掉的话第一次聊天必然 404。
         *  3. 一个都拉不到 → 什么都不改。
         *
         * ### 已拉到的模型条目保留用户设置
         * 同名条目的思考强度**不被覆盖** —— 那是用户调过的。
         */
        private suspend fun detectModels(
            profile: AiProviderProfile,
            applyToStore: Boolean,
        ) {
            _state.update { it.copy(detectingFor = profile.id, detectFailure = null, detectFailureFor = profile.id) }
            if (profile.isPluginProfile) {
                val outcome = pluginManager.refreshModels(profile.id)
                _state.update {
                    it.copy(
                        detectingFor = null,
                        detectFailure = (outcome as? ModelRefresh.Failed)?.let { ModelFetchResult.Unreachable(it.reason) },
                    )
                }
                if (applyToStore) refresh()
                return
            }
            val apiKey = AiCredentialStore.loadForProfile(context.applicationContext, profile.id)
            val result = modelCatalog.fetch(profile.baseUrl, apiKey)
            val fetched = (result as? ModelFetchResult.Success)?.models.orEmpty()
            _state.update {
                it.copy(
                    detectingFor = null,
                    detectFailure = result.takeIf { r -> r !is ModelFetchResult.Success },
                )
            }
            if (fetched.isEmpty() || !applyToStore) return

            val merged = mergeModels(profile.models, fetched)
            val ids = fetched.map { it.id }.toSet()
            val keepCurrent = profile.currentModelId in ids
            providerStore.update(
                profile.copy(
                    models = merged,
                    currentModelId = if (keepCurrent) profile.currentModelId else pickChatModel(fetched).orEmpty(),
                ),
            )
            refresh()
        }

        /**
         * 合并「已有条目」与「服务端列表」。
         *
         * 已有的排前面（保持顺序）且保留用户的思考强度设置；
         * 服务端新出现的追加在后面。
         *
         * 服务端这次没列出的旧条目**保留**：可能是一次没拉到、
         * 也可能是服务端分页，直接删等于抹掉用户的配置。
         *
         * ### 元数据取**服务端本次**的
         * 服务端声明的「支持哪些思考档位」是**当前事实**，
         * 缓存下来的旧值可能已经过时（服务端加了档位、或这个模型下架了）。
         * 所以每次识别都用新值覆盖，只有用户选的 `reasoningEffort` 不动。
         */
        private fun mergeModels(
            existing: List<AiModelEntry>,
            fetched: List<AiDiscoveredModel>,
        ): List<AiModelEntry> {
            val fetchedIds = fetched.map { it.id }.toSet()
            val existingById = existing.associateBy { it.id }
            val refreshed =
                fetched.map { discovered ->
                    existingById[discovered.id]?.copy(
                        displayName = discovered.displayName,
                        supportedEfforts = discovered.supportedEfforts,
                        // 上下文窗口同样按服务端本次声明覆盖：它是「已占用上下文」
                        // 百分比的分母，过时的值会让占用率算错。
                        contextWindow = discovered.contextWindow,
                        // 能不能读图也是服务端声明的事实，同样按本次覆盖。
                        supportsVision = discovered.supportsVision,
                    ) ?: discovered.toEntry()
                }
            // 服务端这次没列出的旧条目接在后面（保留，不删）
            val missing = existing.filter { it.id !in fetchedIds }
            return refreshed + missing
        }

        /** 从拉到的列表里挑一个能聊天的模型；挑不出就退回第一个 */
        private fun pickChatModel(fetched: List<AiDiscoveredModel>): String? = fetched.firstOrNull { isChatModelId(it.id) }?.id ?: fetched.firstOrNull()?.id

        /** 改一份档案 */
        fun update(profile: AiProviderProfile) {
            viewModelScope.launch {
                providerStore.update(profile)
                refresh()
            }
        }

        /** 删一份档案（连带清掉它的 Key） */
        fun delete(id: String) {
            viewModelScope.launch {
                providerStore.delete(id)
                AiCredentialStore.clearForProfile(context.applicationContext, id)
                refresh()
            }
        }

        /** 设为当前使用 */
        fun setActive(id: String) {
            viewModelScope.launch {
                providerStore.setActive(id)
                refresh()
            }
        }

        /** 启用/停用一份档案 */
        fun setEnabled(
            id: String,
            enabled: Boolean,
        ) {
            viewModelScope.launch {
                val profile = providerStore.load().firstOrNull { it.id == id } ?: return@launch
                providerStore.update(profile.copy(enabled = enabled))
                refresh()
            }
        }

        /** 切换某个档案当前使用的模型 */
        fun setCurrentModel(
            profileId: String,
            modelId: String,
        ) {
            viewModelScope.launch {
                val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
                providerStore.update(profile.copy(currentModelId = modelId))
                refresh()
            }
        }

        /**
         * 手动加一个模型名，并直接设为当前使用。
         *
         * ### 为什么需要这条路
         * 模型列表只有两个来源：预设的出厂值、服务端 `/models` 的识别结果。
         * 网关不提供这个接口时列表就是空的 —— 而「自定义」预设的出厂值本来就是空的，
         * 于是填完地址与 Key，「设为当前使用」永远是灰的：界面写着
         * 「可以直接手动输入模型名」，却没有任何能输入的地方。
         *
         * 已经存在同名条目时只切换、不重复添加（识别成功后再手填同一个名字很常见）。
         */
        fun addManualModel(
            profileId: String,
            rawName: String,
        ) {
            val name = rawName.trim()
            if (name.isEmpty()) return
            viewModelScope.launch {
                val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
                val models =
                    if (profile.models.any { it.id == name }) {
                        profile.models
                    } else {
                        // displayName 留空：这个名字是用户自己给的，界面显示 id 即可
                        profile.models + AiModelEntry(id = name)
                    }
                providerStore.update(profile.copy(models = models, currentModelId = name))
                refresh()
            }
        }

        /**
         * 改某个模型的思考强度（挂在模型条目上，不是服务上）
         */
        fun setReasoningEffort(
            profileId: String,
            modelId: String,
            effort: AiReasoningEffort?,
        ) {
            viewModelScope.launch {
                val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
                val models =
                    profile.models.map { entry ->
                        if (entry.id == modelId) entry.copy(reasoningEffort = effort) else entry
                    }
                providerStore.update(profile.copy(models = models))
                refresh()
            }
        }

        /**
         * 手动「重新识别模型」。
         *
         * 与新建时的自动识别走同一条逻辑 ——
         * 用户可能换了服务端地址、加了 Key、或刚 pull 了新模型。
         */
        fun detectModels(profile: AiProviderProfile) {
            viewModelScope.launch { detectModels(profile, applyToStore = true) }
        }

        /** 改档案名字（详情页自动保存，没有「保存」按钮） */
        fun rename(
            profileId: String,
            name: String,
        ) {
            viewModelScope.launch {
                val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
                profileStoreUpdate(profile.copy(name = name))
            }
        }

        /**
         * 改服务地址。
         *
         * 改完**立刻重新识别模型**：地址换了，服务端的模型列表就是另一份，
         * 留着旧列表只会让用户选到一个新服务上不存在的模型。
         */
        fun changeBaseUrl(
            profileId: String,
            baseUrl: String,
        ) {
            viewModelScope.launch {
                val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
                val updated = profile.copy(baseUrl = baseUrl.trim().trimEnd('/'))
                profileStoreUpdate(updated)
                if (updated.baseUrl.isNotBlank()) {
                    detectModels(updated, applyToStore = true)
                }
            }
        }

        /** 写回一份档案并刷新界面 */
        private suspend fun profileStoreUpdate(profile: AiProviderProfile) {
            providerStore.update(profile)
            refresh()
        }

        /**
         * 保存某个档案的 API Key。
         *
         * 密钥库不可用时**直接失败**，绝不退化成明文保存 ——
         * 那等于把第三方账号凭据裸奔在磁盘上。
         *
         * ### 保存成功后**立刻重新识别模型**
         * 新建档案时自动识别会先跑，而那时 Key 还没填，
         * 服务端回 401，模型列表为空 → 界面显示「没能识别模型」。
         * 用户接着填了 Key、点保存，只保存而不重拉模型列表，
         * 这份档案看起来「配好了但其实没有模型」，聊天直接不可用，
         * 而用户完全不知道还差一步点「重新识别」。
         * 所以保存成功后必须再拉一次，让模型列表与实际凭据对齐。
         */
        fun saveApiKey(
            profileId: String,
            apiKey: String,
            onDone: (Boolean) -> Unit = {},
        ) {
            viewModelScope.launch {
                PjmLogger.i(TAG, "开始保存 API Key：profile=$profileId len=${apiKey.length} available=${AiCredentialStore.isAvailable}")
                val ok = AiCredentialStore.saveForProfile(context.applicationContext, profileId, apiKey)
                PjmLogger.i(TAG, "保存 API Key 结果=$ok")
                if (ok) {
                    _state.update {
                        it.copy(hasKeyOf = it.hasKeyOf + (profileId to AiCredentialStore.hasKeyForProfile(context.applicationContext, profileId)))
                    }
                    // Key 变了 → 服务端的模型列表可能整份都不一样了（换账号、换租户）。
                    // 地址没变也要重拉：401 的时候拉不到，现在能拉到了。
                    providerStore.load().firstOrNull { it.id == profileId }?.let { profile ->
                        if (profile.baseUrl.isNotBlank()) {
                            detectModels(profile, applyToStore = true)
                        }
                    }
                }
                onDone(ok)
            }
        }

        /** 清除某个档案的 API Key */
        fun clearApiKey(profileId: String) {
            viewModelScope.launch {
                AiCredentialStore.clearForProfile(context.applicationContext, profileId)
                _state.update { it.copy(hasKeyOf = it.hasKeyOf + (profileId to false)) }
            }
        }

        /**
         * 连通性自检：发一个最小请求，确认地址/Key/模型这套配置真的能用。
         */
        fun testConnection(profile: AiProviderProfile) {
            viewModelScope.launch {
                _state.update { it.copy(testingId = profile.id, testResult = null) }
                if (profile.isPluginProfile) {
                    val outcome = pluginManager.testConnection(profile.id)
                    _state.update {
                        it.copy(
                            testingId = null,
                            testResult = if (outcome.ok) AiProviderTester.TestResult.Success(outcome.detail.asString(context)) else AiProviderTester.TestResult.Failed(outcome.detail),
                        )
                    }
                    return@launch
                }
                val apiKey = AiCredentialStore.loadForProfile(context.applicationContext, profile.id)
                val result = tester.test(profile.baseUrl, profile.currentModelName, apiKey)
                _state.update {
                    it.copy(
                        testingId = null,
                        testResult = result,
                    )
                }
            }
        }

        /** 清掉自检结果 */
        fun clearTestResult() {
            _state.update { it.copy(testResult = null) }
        }

        // ---- 插件档案的登录：委托给 PluginProviderAuth ----
        internal val pluginAuth by lazy {
            PluginProviderAuth(viewModelScope, providerStore, pluginManager, _state) { id -> providerStore.load().firstOrNull { it.id == id }?.let { detectModels(it, applyToStore = true) } }
        }

        fun refreshPluginAuth(profileId: String) = pluginAuth.refresh(profileId)

        fun beginPluginLogin(profileId: String) = pluginAuth.begin(profileId)

        fun cancelPluginLogin() = pluginAuth.cancel()

        fun logoutPlugin(profileId: String) = pluginAuth.logout(profileId)

        companion object {
            private const val TAG = "AiProvidersVM"

            /** 全部预设 */
            val presets: List<AiProviderPreset> get() = AiProviderPresets.all
        }
    }
