package com.dhhxfggg.pjm.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiModelCatalog
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.AiStartupGate
import com.dhhxfggg.pjm.domain.ai.ChatContextBudgetStore
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.ModelFetchResult
import com.dhhxfggg.pjm.domain.ai.backup.AiPackageIo
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelSettings
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelStore
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingClient
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingCredentialStore
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingOutcome
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingSettings
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingSettingsStore
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticBuildResult
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticFailure
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticRetrieval
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticStatus
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeDoc
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportFailure
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportOutcome
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImporter
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgePackage
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.MemoryArchive
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidate
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidateStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryPackage
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.ai.search.SearchSettings
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiToolRegistry
import com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
 * 一次导入 / 导出的结果。
 *
 * VM 里不放 R.string：文案属于界面层，而这里只需要说清「发生了哪一类事」。
 * [arg] 是可选的数字（导出了几条、合并了几条），由界面决定放在句子的哪里。
 */
data class PackageNotice(
    val kind: Kind,
    val arg: String? = null,
    val failure: AiPackageIo.PackageFailure? = null, // 失败原因（类型化）；界面按语言映射
) {
    enum class Kind {
        EXPORT_EMPTY,
        EXPORT_FAILED,
        IMPORT_INVALID,
        IMPORT_FAILED,
        IMPORT_DONE,
        ARCHIVE_EMPTY,
        ARCHIVE_RESTORED,
        ARCHIVE_RESTORE_FAILED,
        ARCHIVE_CLEARED,
    }
}

/**
 * 一份等待交给系统分享的导出文件。
 *
 * 导出改成了「写进缓存 + 打开系统分享」，而不是让用户先选保存位置：
 * 文件已经写好，界面只需要拿它去拉起 chooser。文件不能放在 VM 之外
 * 临时拼路径，否则分享那一刻文件可能已被清理。
 */
data class ShareRequest(
    val file: File,
    val mimeType: String,
)

/**
 * AI 设置**这一组页面**的状态层。
 *
 * AI 首页只放出口，具体配置分散在模型、人格、记忆、向量、后台任务、
 * 联网搜索、授权这几个子页里；它们共用同一个 ViewModel，避免每个子页
 * 各读一遍磁盘、各存一份可能互相覆盖的快照。
 *
 * ### 四份配置，四个所有者
 *  - 模型服务 → [AiProviderStore]（独立 DataStore，**列表与编辑在另一个页面**）
 *  - 人格     → [AiPersonaStore]（独立 DataStore，**列表与编辑在另一个页面**）
 *  - 授权范围 → [AgentPolicyStore]（独立 DataStore）
 *  - 对话记录 → Room（聊天表）
 *
 * 首页只做「总线」：显示每份配置的摘要 + 给出口。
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
        @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
        private val policyStore: AgentPolicyStore,
        private val personaStore: AiPersonaStore,
        private val providerStore: AiProviderStore,
        private val searchStore: SearchSettingsStore,
        private val memoryStore: MemoryStore,
        private val memoryCandidates: MemoryCandidateStore,
        private val knowledgeStore: KnowledgeStore,
        private val knowledgeImporter: KnowledgeImporter,
        private val chatService: ChatService,
        private val toolRegistry: AiToolRegistry,
        private val toolPreferences: ToolPreferencesStore,
        private val taskModelStore: AiTaskModelStore,
        private val digestStore: SessionDigestStore,
        private val embeddingStore: EmbeddingSettingsStore,
        private val semanticRetrieval: SemanticRetrieval,
        private val embeddingClient: EmbeddingClient,
        private val modelCatalog: AiModelCatalog,
        private val contextBudgetStore: ChatContextBudgetStore,
    ) : ViewModel() {
        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()
        val contextBudgetMode get() = contextBudgetStore.mode

        init {
            observe()
            refreshEmbeddingKey()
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
                memoryCandidates.pending.collect { list ->
                    _state.update { it.copy(memoryCandidates = list) }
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
            refreshArchiveCount()
            // 后台任务模型（长对话摘要用哪个）
            viewModelScope.launch {
                taskModelStore.settings.collect { next ->
                    _state.update { it.copy(taskModels = next) }
                }
            }
            // 语义检索：开关、模型、索引进度都是本页要回答的问题
            viewModelScope.launch {
                embeddingStore.settings.collect { next ->
                    _state.update { it.copy(embeddingSettings = next) }
                    refreshSemanticStatus()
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
            viewModelScope.launch {
                // 真实 App 里能力包装配已挪到后台；先等闸门，避免设置页短暂显示空清单。
                AiStartupGate.awaitReady()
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

        /** 一次删除多份资料（选择模式） */
        fun deleteKnowledgeMany(ids: Collection<String>) {
            if (ids.isEmpty()) return
            viewModelScope.launch { runCatching { knowledgeStore.deleteMany(ids) } }
        }

        /**
         * 全文搜索知识库正文。
         *
         * 读取与匹配在 [KnowledgeStore.searchText] 的 IO 上下文里完成；
         * 本方法保持挂起，让界面能用 LaunchedEffect 的取消来中止旧查询。
         */
        suspend fun searchKnowledgeText(query: String): Map<String, String> = runCatching { knowledgeStore.searchText(query) }.getOrDefault(emptyMap())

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

        // ---- 记忆 / 知识包：导出与导入 ----

        /**
         * 导出记忆包（含冷库）。
         *
         * 冷库也一起带上：这份文件的用途就是「换机 / 备份」，
         * 只带走热记忆等于把刚被挤出去的那部分留在旧机器上。
         */
        fun exportMemory() {
            runPackageTask {
                val book = memoryStore.load()
                val archive = MemoryArchive.read(appContext)
                val text = MemoryPackage.encode(book, archive)
                val written = AiPackageIo.writeExportFile(appContext, AiPackageIo.exportName("pjm-memory"), text)
                written.fold(
                    onSuccess = { file ->
                        _state.update {
                            it.copy(pendingShare = ShareRequest(file, "application/json"))
                        }
                        null
                    },
                    onFailure = { PackageNotice(PackageNotice.Kind.EXPORT_FAILED, failure = AiPackageIo.failureOf(it)) },
                )
            }
        }

        /** 解析记忆包 → 进入**待确认**状态，由界面问一次再真正合并 */
        fun importMemory(uri: Uri) {
            runPackageTask {
                val raw =
                    AiPackageIo.readText(appContext, uri).getOrElse {
                        return@runPackageTask PackageNotice(PackageNotice.Kind.IMPORT_FAILED, failure = AiPackageIo.failureOf(it))
                    }
                val content =
                    MemoryPackage.decode(raw)
                        ?: return@runPackageTask PackageNotice(PackageNotice.Kind.IMPORT_INVALID)
                _state.update { it.copy(pendingMemoryImport = content) }
                null
            }
        }

        fun cancelMemoryImport() {
            _state.update { it.copy(pendingMemoryImport = null) }
        }

        /** 确认导入：合并条目、把包里的冷库条目追加到本机冷库 */
        fun confirmMemoryImport() {
            val content = _state.value.pendingMemoryImport ?: return
            _state.update { it.copy(pendingMemoryImport = null) }
            runPackageTask {
                // 合并失败必须让 runPackageTask 接住并显示「导入失败」；
                // 吞掉异常再报「已导入」会让用户以为记忆已经在了。
                memoryStore.merge(content.book)
                if (content.archive.isNotEmpty()) MemoryArchive.append(appContext, content.archive)
                PackageNotice(PackageNotice.Kind.IMPORT_DONE, content.total.toString())
            }
        }

        /** 冷库里的条目全部回到热记忆（回不去的会被再次挤回冷库，不丢） */
        fun restoreArchive() {
            runPackageTask {
                val restored =
                    try {
                        // merge 成功才替换/清掉冷库；失败时旧文件原样保留。
                        MemoryArchive.restore(appContext) { entries ->
                            memoryStore.merge(MemoryBook(entries = entries), archiveOverflow = false)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        return@runPackageTask PackageNotice(PackageNotice.Kind.ARCHIVE_RESTORE_FAILED, e.message)
                    }
                if (restored == 0) return@runPackageTask PackageNotice(PackageNotice.Kind.ARCHIVE_EMPTY)
                PackageNotice(PackageNotice.Kind.ARCHIVE_RESTORED, restored.toString())
            }
        }

        fun clearArchive() {
            runPackageTask {
                MemoryArchive.clear(appContext)
                refreshArchiveCount()
                PackageNotice(PackageNotice.Kind.ARCHIVE_CLEARED)
            }
        }

        /** 导出知识包（逐份带原文） */
        fun exportKnowledge() {
            runPackageTask {
                val docs =
                    knowledgeStore.load().mapNotNull { doc ->
                        val text = knowledgeStore.textOf(doc.id) ?: return@mapNotNull null
                        KnowledgePackage.Doc(
                            title = doc.title,
                            text = text,
                            source = doc.source,
                            enabled = doc.enabled,
                        )
                    }
                if (docs.isEmpty()) return@runPackageTask PackageNotice(PackageNotice.Kind.EXPORT_EMPTY)
                val written =
                    AiPackageIo.writeExportFile(
                        appContext,
                        AiPackageIo.exportName("pjm-knowledge"),
                        KnowledgePackage.encode(docs),
                    )
                written.fold(
                    onSuccess = { file ->
                        _state.update {
                            it.copy(pendingShare = ShareRequest(file, "application/json"))
                        }
                        null
                    },
                    onFailure = { PackageNotice(PackageNotice.Kind.EXPORT_FAILED, failure = AiPackageIo.failureOf(it)) },
                )
            }
        }

        /** 解析知识包 → 待确认 */
        fun importKnowledge(uri: Uri) {
            runPackageTask {
                val raw =
                    AiPackageIo.readText(appContext, uri).getOrElse {
                        return@runPackageTask PackageNotice(PackageNotice.Kind.IMPORT_FAILED, failure = AiPackageIo.failureOf(it))
                    }
                val docs =
                    KnowledgePackage.decode(raw)
                        ?: return@runPackageTask PackageNotice(PackageNotice.Kind.IMPORT_INVALID)
                if (docs.isEmpty()) return@runPackageTask PackageNotice(PackageNotice.Kind.IMPORT_INVALID)
                _state.update { it.copy(pendingKnowledgeImport = docs) }
                null
            }
        }

        fun cancelKnowledgeImport() {
            _state.update { it.copy(pendingKnowledgeImport = null) }
        }

        /**
         * 确认导入知识包。
         *
         * 逐份走 [KnowledgeStore.addDocument]：重新起 id、重新切块。
         * 同名资料**不合并**（本机没有「同名即同一份」的约定），
         * 所以确认文案里要直说「会重复出现」。
         */
        fun confirmKnowledgeImport() {
            val docs = _state.value.pendingKnowledgeImport ?: return
            _state.update { it.copy(pendingKnowledgeImport = null) }
            runPackageTask {
                var imported = 0
                docs.forEach { doc ->
                    val created =
                        runCatching {
                            knowledgeStore.addDocument(title = doc.title, text = doc.text, source = doc.source)
                        }.getOrNull() ?: return@forEach
                    // 导出方停用的资料，导入后也应保持停用 —— 别偷偷打开用户关掉的东西
                    if (!doc.enabled) runCatching { knowledgeStore.setEnabled(created.id, false) }
                    imported++
                }
                PackageNotice(PackageNotice.Kind.IMPORT_DONE, imported.toString())
            }
        }

        /** 清掉一次性的导入/导出结果 */
        fun clearPackageNotice() {
            _state.update { it.copy(packageNotice = null) }
        }

        /** 分享已经拉起（或失败已提示），清掉请求避免重组时再弹一次 */
        fun clearPendingShare() {
            _state.update { it.copy(pendingShare = null) }
        }

        private fun refreshArchiveCount() {
            viewModelScope.launch {
                val count = runCatching { MemoryArchive.count(appContext) }.getOrDefault(0)
                _state.update { it.copy(archiveCount = count) }
            }
        }

        /**
         * 跑一次导入/导出。
         *
         * 三道保证与知识导入一致：不重入、不崩界面、结果留到用户看见。
         */
        private fun runPackageTask(block: suspend () -> PackageNotice?) {
            if (_state.value.packageBusy) return
            _state.update { it.copy(packageBusy = true) }
            viewModelScope.launch {
                val notice =
                    try {
                        block()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        PackageNotice(PackageNotice.Kind.IMPORT_FAILED, failure = AiPackageIo.failureOf(e))
                    }
                if (notice != null) _state.update { it.copy(packageNotice = notice) }
                _state.update { it.copy(packageBusy = false) }
                refreshArchiveCount()
            }
        }

        /** 改后台任务模型配置（摘要开关 / 摘要用的服务与模型） */
        fun saveTaskModels(next: AiTaskModelSettings) {
            viewModelScope.launch { runCatching { taskModelStore.save(next) } }
        }

        /** 语义检索的开关与服务/模型 */
        fun saveEmbeddingSettings(next: EmbeddingSettings) {
            // 换了模型/开关后，上一次「已新增 N 段」不再属于当前配置，先清掉
            _state.update { it.copy(semanticAdded = null, semanticError = null) }
            viewModelScope.launch { runCatching { embeddingStore.save(next) } }
        }

        /** 保存向量服务自己的 Key；与对话模型的服务凭据完全分开 */
        fun saveEmbeddingApiKey(
            apiKey: String,
            onDone: (Boolean) -> Unit = {},
        ) {
            viewModelScope.launch {
                val saved = EmbeddingCredentialStore.save(appContext, apiKey)
                if (saved) {
                    _state.update { it.copy(embeddingHasKey = EmbeddingCredentialStore.hasKey(appContext)) }
                }
                onDone(saved)
            }
        }

        /**
         * 重新读向量 Key 状态。
         *
         * Key 存在 SharedPreferences 里，不是 DataStore 的流；进入向量页时主动
         * 刷新一次，避免显示旧状态。
         */
        fun refreshEmbeddingKey() {
            viewModelScope.launch {
                val hasKey = withContext(Dispatchers.IO) { EmbeddingCredentialStore.hasKey(appContext) }
                _state.update { it.copy(embeddingHasKey = hasKey) }
            }
        }

        /** 清除向量服务的 Key；对话模型的服务凭据不受影响 */
        fun clearEmbeddingApiKey() {
            viewModelScope.launch {
                EmbeddingCredentialStore.clear(appContext)
                _state.update { it.copy(embeddingHasKey = false) }
            }
        }

        /**
         * 用一条最小输入验证向量服务地址、模型和 Key。
         *
         * 只发一条短文本；成功返回维度，失败返回 HTTP / 网络原因。
         * 它不写索引，也不改变任何配置，纯粹是「填完先试一下」。
         */
        fun testEmbeddingService(
            baseUrl: String,
            modelId: String,
            onDone: (EmbeddingOutcome) -> Unit,
        ) {
            viewModelScope.launch {
                onDone(embeddingClient.embed(baseUrl.trim(), modelId.trim(), listOf("PJM embedding test")))
            }
        }

        /** 从 /models 拉模型名；Key 用独立的向量槽位，不读聊天档案 */
        fun fetchEmbeddingModels(
            baseUrl: String,
            onDone: (ModelFetchResult) -> Unit,
        ) {
            viewModelScope.launch {
                onDone(modelCatalog.fetch(baseUrl.trim(), EmbeddingCredentialStore.load(appContext)))
            }
        }

        /**
         * 建立/补齐向量索引。
         *
         * 这是本页唯一会**批量**发请求的操作，所以它必须是用户点出来的：
         * 打开开关只代表「可以用」，什么时候为整个库付钱由这一下决定。
         */
        fun buildSemanticIndex() {
            if (_state.value.semanticBusy) return
            viewModelScope.launch {
                _state.update {
                    it.copy(
                        semanticBusy = true,
                        semanticProgress = 0 to 0,
                        semanticAdded = null,
                        semanticError = null,
                    )
                }
                val result =
                    try {
                        semanticRetrieval.build { done, total ->
                            _state.update { current -> current.copy(semanticProgress = done to total) }
                        }
                    } catch (e: CancellationException) {
                        // 取消不是失败：原样抛出，别在已取消的作用域里写「构建失败」
                        throw e
                    } catch (e: Throwable) {
                        SemanticBuildResult.Failure(SemanticFailure.Unexpected(e.message ?: e.javaClass.simpleName))
                    }
                _state.update {
                    it.copy(
                        semanticBusy = false,
                        semanticProgress = null,
                        semanticAdded = (result as? SemanticBuildResult.Success)?.added,
                        semanticError = (result as? SemanticBuildResult.Failure)?.reason,
                    )
                }
                refreshSemanticStatus()
            }
        }

        /** 进度变了、开关换了都重读一次；读失败不显示旧数字 */
        private suspend fun refreshSemanticStatus() {
            val status =
                try {
                    semanticRetrieval.status()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            _state.update { it.copy(semanticStatus = status) }
        }

        /** 手动记住一条 */
        fun addMemory(text: String) = viewModelScope.launch { runCatching { memoryStore.addEntry(text) } }

        /** 采纳一条候选：先写记忆库，成功才移除候选（顺序不能反，失败时两边都要保住）。 */
        fun approveMemoryCandidate(id: String) {
            val candidate = _state.value.memoryCandidates.firstOrNull { it.id == id } ?: return
            viewModelScope.launch {
                // 先写记忆库，成功（非 null）才移除候选；失败/重复时保留候选并提示，不再静默丢弃。
                val added = runCatching { memoryStore.addUnique(candidate.text, candidate.importance) }.getOrNull()
                if (added != null) {
                    runCatching { memoryCandidates.remove(id) }
                } else {
                    AppNoticeBus.warning(title = appContext.getString(R.string.ai_memory_save_failed))
                }
            }
        }

        /** 忽略：这句话以后不会再被整理出来 */
        fun rejectMemoryCandidate(id: String) {
            viewModelScope.launch { runCatching { memoryCandidates.reject(id) } }
        }

        fun deleteMemory(id: String) {
            viewModelScope.launch { runCatching { memoryStore.deleteEntry(id) } }
        }

        /** 一次删除多条记忆（选择模式） */
        fun deleteMemories(ids: Collection<String>) {
            if (ids.isEmpty()) return
            viewModelScope.launch { runCatching { memoryStore.deleteEntries(ids) } }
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
         * 恢复默认授权：四档全部回到「每次询问」。
         *
         * 默认值是「每次询问」：任何工具执行前都会弹审批卡，不会静默做任何事。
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
            /** 从对话里整理出来、等用户确认的记忆 */
            val memoryCandidates: List<MemoryCandidate> = emptyList(),
            /** 知识库文档 */
            val knowledgeDocs: List<KnowledgeDoc> = emptyList(),
            /** 正在导入（文件解析 / 网页抓取） */
            val knowledgeImportBusy: Boolean = false,
            /** 最近一次导入的结果；null 表示没有要显示的提示 */
            val knowledgeImportResult: KnowledgeImportOutcome? = null,
            /** 冷库里的条数（记忆弹窗里显示） */
            val archiveCount: Int = 0,
            /** 正在读/写导入导出文件 */
            val packageBusy: Boolean = false,
            /** 最近一次导入/导出的结果；null 表示没有要提示的 */
            val packageNotice: PackageNotice? = null,
            /** 刚写好、等待界面打开系统分享的导出文件 */
            val pendingShare: ShareRequest? = null,
            /** 已解析、等待用户确认的记忆包 */
            val pendingMemoryImport: MemoryPackage.Content? = null,
            /** 已解析、等待用户确认的知识包 */
            val pendingKnowledgeImport: List<KnowledgePackage.Doc>? = null,
            /** 后台任务模型（长对话摘要） */
            val taskModels: AiTaskModelSettings = AiTaskModelSettings(),
            /** 语义检索的开关与服务/模型 */
            val embeddingSettings: EmbeddingSettings = EmbeddingSettings(),
            /** 已索引段落数 / 总段落数 */
            val semanticStatus: SemanticStatus? = null,
            val semanticBusy: Boolean = false,
            /** 建立索引的进度（done to total）；null = 没在跑 */
            val semanticProgress: Pair<Int, Int>? = null,
            /** 上一次建立索引新增了几段；null = 还没建过 */
            val semanticAdded: Int? = null,
            val semanticError: SemanticFailure? = null,
            /** 已经有摘要的会话数 */
            val digestCount: Int = 0,
            /** 全部服务档案（选摘要模型时要列出每份档案里的模型） */
            val profiles: List<com.dhhxfggg.pjm.domain.ai.AiProviderProfile> = emptyList(),
            /** 向量服务是否已保存 Key（只读状态，凭据在 EmbeddingCredentialStore） */
            val embeddingHasKey: Boolean = false,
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
