package com.dhhxfggg.pjm.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelSettings
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelStore
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeDoc
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportFailure
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportOutcome
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImporter
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 授权范围的四个能力域。
 *
 * 单独定义而不是直接传 `when` 分支字符串：调用方（设置页）与状态层
 * 必须对「有哪几档」有一致的认知。散成字符串时，页面里写错一个字
 * 不会编译失败，只会表现为「点了没反应」。
 */
enum class PermissionScope {
    Read,
    Modify,
    Delete,
    Search,
}

/**
 * AI 设置页的状态层。
 *
 * ### 这一页管四份配置，四个所有者
 *  - 模型服务 → [AiProviderStore]（独立 DataStore，**列表与编辑在另一个页面**）
 *  - 人格     → [AiPersonaStore]（独立 DataStore，**列表与编辑在另一个页面**）
 *  - 授权范围 → [AgentPolicyStore]（独立 DataStore）
 *  - 对话记录 → Room（聊天表）
 *
 * 本页只做「总线」：显示每份配置的摘要 + 给出口。
 *
 * ### 为什么人格与模型服务都不在本页直接编辑
 * 两者都是**多条目**的：模型服务有 N 份档案，人格有 N 份。塞进本页会得到一个
 * 很长的表单，「哪一组是当前生效的」根本说不清。各自独立成二级页面之后，
 * 本页每一行只回答一个问题：**现在生效的是什么**。
 *
 * 这些各有各的存储理由，所以不能合并成一个设置项 ——
 * 但**在本页它们是同一个用户心智模型**，所以由一个 VM 统一编排。
 */
@HiltViewModel
class AiSettingsViewModel
    @Inject
    constructor(
        private val policyStore: AgentPolicyStore,
        private val personaStore: AiPersonaStore,
        private val providerStore: AiProviderStore,
        private val searchStore: SearchSettingsStore,
        private val memoryStore: MemoryStore,
        private val knowledgeStore: KnowledgeStore,
        private val knowledgeImporter: KnowledgeImporter,
        private val chatService: ChatService,
        private val toolRegistry: AiToolRegistry,
        private val toolPreferences: ToolPreferencesStore,
        private val taskModelStore: AiTaskModelStore,
        private val digestStore: SessionDigestStore,
    ) : ViewModel() {
        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()

        init {
            observe()
        }

        /**
         * 订阅三份配置的**变化流**，而不是启动时读一次快照。
         *
         * ### 为什么不能只 load() 一次
         * 本页的说明文字（「当前默认人格是哪份」、服务摘要、会话数）都来自别的页面：
         * 用户在「管理人格」里改了默认人格、或在「模型服务」里换了档，返回本页时
         * 那些小字必须跟着变。读一次快照的话，它们会永远停在
         * **进入本页那一刻的值** —— 界面看起来正常，但写的是旧事实。
         *
         * DataStore 的 `data` 是热流，每次写盘都会重新发射，订阅它天然拿到最新值。
         * 模型服务摘要用 `combine`：它是「档案列表 + 当前指针」两个流的合成，
         * 少订阅任何一个都会在「只切了指针」时显示旧名字。
         */
        private fun observe() {
            viewModelScope.launch {
                // 人格书：改默认、改名、增删都会重新发射
                personaStore.book.collect { book ->
                    _state.update { it.copy(personaBook = book, loaded = true) }
                }
            }
            viewModelScope.launch {
                // 授权范围：每个开关的写入都落在这份 DataStore 上
                policyStore.policy.collect { policy ->
                    _state.update { it.copy(policy = policy) }
                }
            }
            viewModelScope.launch {
                // 服务摘要 = 档案列表 × 当前指针
                combine(providerStore.profiles, providerStore.activeId) { all, id ->
                    // 用服务端给的**好看名字**（`label`）而不是请求体里那份 id：
                    // 网关的 id 常是 `codearts/deepseek-v4.1-flash-1017` 这种长串。
                    // 指针可能指向已删除/停用的档案，回退规则与 [AiProviderStore.loadActive] 一致。
                    val active =
                        all.firstOrNull { it.id == id && it.enabled && it.isComplete }
                            ?: all.firstOrNull { it.enabled && it.isComplete }
                    active?.let { profile ->
                        "${profile.displayName} · ${profile.currentModel?.label ?: profile.currentModelName}"
                    }
                }.collect { summary ->
                    _state.update { it.copy(providerSummary = summary) }
                }
            }
            viewModelScope.launch {
                // 联网搜索配置：改了提供商或 Key 之后，本页的摘要要跟着变
                searchStore.settings.collect { search ->
                    _state.update { it.copy(searchSettings = search) }
                }
            }
            viewModelScope.launch {
                // 长期记忆：开关与条目都是热流，增删改后本页摘要立刻跟着变
                memoryStore.settings.collect { settings ->
                    _state.update { it.copy(memorySettings = settings) }
                }
            }
            viewModelScope.launch {
                memoryStore.book.collect { book ->
                    _state.update { it.copy(memoryBook = book) }
                }
            }
            viewModelScope.launch {
                knowledgeStore.docs.collect { docs ->
                    _state.update { it.copy(knowledgeDocs = docs) }
                }
            }
            viewModelScope.launch {
                refreshSessionCount()
            }
            // 后台任务模型（长对话摘要用哪个）
            viewModelScope.launch {
                taskModelStore.settings.collect { next ->
                    _state.update { it.copy(taskModels = next) }
                }
            }
            // 摘要条数：让「这个功能真的在工作」可被观察
            viewModelScope.launch {
                digestStore.all.collect { all ->
                    _state.update { it.copy(digestCount = all.size) }
                }
            }
            // 可选的服务档案与模型（选摘要模型时要列出来）
            viewModelScope.launch {
                providerStore.profiles.collect { all ->
                    _state.update { it.copy(profiles = all) }
                }
            }
            // 工具清单：注册表在启动时一次性装满，之后不再变化，所以读一次快照即可；
            // 会变的是**停用名单**，它与快照合成出每一行的实际状态。
            refreshTools()
            viewModelScope.launch {
                toolPreferences.disabled.collect { disabled ->
                    _state.update { state ->
                        state.copy(
                            disabledTools = disabled,
                            tools = state.tools.map { it.copy(disabled = it.name in disabled) },
                        )
                    }
                }
            }
        }

        /**
         * 读一次能力清单。
         *
         * 注册表侧不是热流：包在启动时注册完就固定了（卸载/重装包会发生，
         * 但那一刻 App 正在重启）。所以这里不做订阅，进页面重读一次即可。
         */
        private fun refreshTools() {
            val rows =
                toolRegistry.entries().map { registered ->
                    ToolRow(
                        packId = registered.packId,
                        name = registered.tool.name,
                        actionClass = registered.tool.actionClass,
                    )
                }
            _state.update { state ->
                state.copy(
                    tools = rows.map { it.copy(disabled = it.name in state.disabledTools) },
                )
            }
        }

        /** 单独启用/停用一个能力（闸门会按这份名单硬拒绝，不只是从清单里拿掉） */
        fun setToolEnabled(
            name: String,
            enabled: Boolean,
        ) {
            viewModelScope.launch { runCatching { toolPreferences.setEnabled(name, enabled) } }
        }

        /** 一键恢复：把所有被停用的能力重新打开 */
        fun enableAllTools() {
            viewModelScope.launch { runCatching { toolPreferences.enableAll() } }
        }

        /** 知识库：粘贴的文本 */
        fun addKnowledge(
            title: String,
            text: String,
        ) {
            runKnowledgeImport { knowledgeImporter.importText(title, text) }
        }

        /** 知识库：从系统文件选择器拿到的文件 */
        fun importKnowledgeFile(uri: Uri) {
            runKnowledgeImport { knowledgeImporter.importFile(uri) }
        }

        /** 知识库：从网页链接 */
        fun importKnowledgeUrl(url: String) {
            runKnowledgeImport { knowledgeImporter.importUrl(url) }
        }

        /** 清掉导入提示（成功/失败的横幅），下次打开弹窗时不重复出现 */
        fun clearKnowledgeImport() {
            _state.update { it.copy(knowledgeImportResult = null) }
        }

        /**
         * 跑一次导入。
         *
         * ### 三道保证
         *  1. **不重入**：解析一本书要几秒，用户可能连点两次 —— 第二次直接丢掉，
         *     否则同一份资料会进库两遍。
         *  2. **不崩界面**：导入会碰文件系统与网络，任何异常都收敛成一条失败提示；
         *     但协程取消必须放行，否则「退出页面」会被当成导入失败。
         *  3. **结果留到用户看见**：成功后不清空，直到用户下一次导入或手动清掉。
         */
        private fun runKnowledgeImport(block: suspend () -> KnowledgeImportOutcome) {
            if (_state.value.knowledgeImportBusy) return
            _state.update { it.copy(knowledgeImportBusy = true, knowledgeImportResult = null) }
            viewModelScope.launch {
                val outcome =
                    try {
                        block()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        KnowledgeImportOutcome.Failure(KnowledgeImportFailure.UNREADABLE, e.message)
                    }
                _state.update { it.copy(knowledgeImportBusy = false, knowledgeImportResult = outcome) }
            }
        }

        fun deleteKnowledge(id: String) {
            viewModelScope.launch { runCatching { knowledgeStore.delete(id) } }
        }

        fun toggleKnowledge(
            id: String,
            enabled: Boolean,
        ) {
            viewModelScope.launch { runCatching { knowledgeStore.setEnabled(id, enabled) } }
        }

        /** 改长期记忆的开关（总开关 / 记忆 / 知识库） */
        fun saveMemorySettings(next: AiMemorySettings) {
            viewModelScope.launch { runCatching { memoryStore.saveSettings(next) } }
        }

        /** 改后台任务模型配置（摘要开关 / 摘要用的服务与模型） */
        fun saveTaskModels(next: AiTaskModelSettings) {
            viewModelScope.launch { runCatching { taskModelStore.save(next) } }
        }

        /** 手动记住一条 */
        fun addMemory(text: String) {
            viewModelScope.launch { runCatching { memoryStore.addEntry(text) } }
        }

        fun deleteMemory(id: String) {
            viewModelScope.launch { runCatching { memoryStore.deleteEntry(id) } }
        }

        fun toggleMemoryPin(
            id: String,
            pinned: Boolean,
        ) {
            viewModelScope.launch { runCatching { memoryStore.setPinned(id, pinned) } }
        }

        fun saveMemoryProfile(profile: String) {
            viewModelScope.launch { runCatching { memoryStore.updateProfile(profile) } }
        }

        /** 改联网搜索配置（提供方 / Key / 开关） */
        fun saveSearch(next: SearchSettings) {
            viewModelScope.launch {
                runCatching { searchStore.save(next) }
            }
        }

        /** 刷新对话会话数（清除历史后要重读） */
        private suspend fun refreshSessionCount() {
            val sessions = runCatching { chatService.sessions().size }.getOrDefault(0)
            _state.update { it.copy(sessionCount = sessions, loaded = true) }
        }

        /** 重新读一次会话数（清空历史后由界面调用，或本页自身更新） */
        fun load() {
            viewModelScope.launch { refreshSessionCount() }
        }

        /** 改一档授权（允许 / 每次询问 / 拒绝） */
        fun setAccess(
            scope: PermissionScope,
            access: AgentPolicy.Access,
        ) {
            updatePolicy { policy ->
                when (scope) {
                    PermissionScope.Read -> policy.copy(read = access)
                    PermissionScope.Modify -> policy.copy(modify = access)
                    PermissionScope.Delete -> policy.copy(delete = access)
                    PermissionScope.Search -> policy.copy(search = access)
                }
            }
        }

        /**
         * 恢复默认授权：四档全部拒绝。
         *
         * 默认值就是「全关」，所以「恢复默认」等于「把 AI 收回笼子里」——
         * 这个动作永远朝着更安全的方向，不需要二次确认。
         */
        fun resetPolicy() {
            updatePolicy { AgentPolicy() }
        }

        /**
         * 清除全部对话记录。
         *
         * 不可逆操作，界面上必须先二次确认 —— 这里只负责执行。
         * 人格不跟着清：那是用户手写的配置，与「聊天记录」是两件事。
         */
        fun clearHistory(onDone: (Boolean) -> Unit = {}) {
            viewModelScope.launch {
                runCatching { chatService.clearAll() }
                    .onSuccess {
                        refreshSessionCount()
                        onDone(true)
                    }.onFailure { onDone(false) }
            }
        }

        /**
         * 改一项策略。
         *
         * ### 为什么变换要发生在 store 内部
         * 以界面上的 `policy` 快照为基准、再整份写回，连续两次快速开关会丢更新：
         * 第一次的写入还没回推到 `_state`，第二次又拿着旧快照覆盖了它 ——
         * 界面显示与实际策略从此不一致，而用户看不出是哪一步丢的。
         * 让 store 在写事务里读最新值再变换，两次操作天然串行。
         */
        private fun updatePolicy(transform: (AgentPolicy) -> AgentPolicy) {
            viewModelScope.launch {
                runCatching { policyStore.mutate(transform) }
            }
        }

        /** 界面状态 */
        data class UiState(
            /** 当前授权范围 */
            val policy: AgentPolicy = AgentPolicy(),
            /** 全部人格 + 默认指针 */
            val personaBook: AiPersonaBook = AiPersonaBook.INITIAL,
            /** 当前生效的服务摘要（名称 · 模型）；未配置时为 null */
            val providerSummary: String? = null,
            /** 联网搜索配置 */
            val searchSettings: SearchSettings = SearchSettings(),
            /** 长期记忆开关 */
            val memorySettings: AiMemorySettings = AiMemorySettings(),
            /** 记忆库（画像 + 条目） */
            val memoryBook: MemoryBook = MemoryBook.EMPTY,
            /** 知识库文档 */
            val knowledgeDocs: List<KnowledgeDoc> = emptyList(),
            /** 正在导入（文件解析 / 网页抓取） */
            val knowledgeImportBusy: Boolean = false,
            /** 最近一次导入的结果；null 表示没有要显示的提示 */
            val knowledgeImportResult: KnowledgeImportOutcome? = null,
            /** 后台任务模型（长对话摘要） */
            val taskModels: AiTaskModelSettings = AiTaskModelSettings(),
            /** 已经有摘要的会话数 */
            val digestCount: Int = 0,
            /** 全部服务档案（选摘要模型时要列出每份档案里的模型） */
            val profiles: List<com.dhhxfggg.pjm.domain.ai.AiProviderProfile> = emptyList(),
            /** 已注册的能力清单（按包的注册顺序，每个都带当前停用状态） */
            val tools: List<ToolRow> = emptyList(),
            /** 被单独停用的能力名 */
            val disabledTools: Set<String> = emptySet(),
            /** 对话会话数 */
            val sessionCount: Int = 0,
            /** 是否已读完配置 */
            val loaded: Boolean = false,
        ) {
            /** 当前默认人格（人格入口那一行的说明） */
            val defaultPersona get() = personaBook.resolve()
        }

        /**
         * 工具清单里的一行。
         *
         * @property name 模型调用时用的函数名，原样显示（与聊天里的工具记录对得上）
         * @property disabled 用户单独停用了它
         */
        data class ToolRow(
            val packId: String,
            val name: String,
            val actionClass: AiActionClass,
            val disabled: Boolean = false,
        )
    }
