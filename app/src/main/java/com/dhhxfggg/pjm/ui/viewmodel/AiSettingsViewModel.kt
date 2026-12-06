package com.dhhxfggg.pjm.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicyStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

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
        private val chatService: ChatService,
    ) : ViewModel() {
        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()

        init {
            load()
        }

        /** 读配置 */
        fun load() {
            viewModelScope.launch {
                val policy = policyStore.load()
                val personaBook = personaStore.load()
                val sessions = chatService.sessions().size
                val active = providerStore.loadActive()
                _state.update {
                    it.copy(
                        policy = policy,
                        personaBook = personaBook,
                        // 用服务端给的**好看名字**（`label`）而不是请求体里那份 id：
                        // 网关的 id 常是 `codearts/deepseek-v4.1-flash-1017` 这种长串。
                        providerSummary =
                            active?.let { profile ->
                                "${profile.displayName} · ${profile.currentModel?.label ?: profile.currentModelName}"
                            },
                        sessionCount = sessions,
                        loaded = true,
                    )
                }
            }
        }

        /** 改「允许读取资源柜清单」 */
        fun setAllowReadMeta(allow: Boolean) {
            updatePolicy { it.copy(allowReadMeta = allow) }
        }

        /** 改「允许读取文件内容与日志」 */
        fun setAllowReadContent(allow: Boolean) {
            updatePolicy { it.copy(allowReadContent = allow) }
        }

        /** 改「允许修改应用设置」 */
        fun setAllowSettings(allow: Boolean) {
            updatePolicy { it.copy(allowSettings = allow) }
        }

        /** 改「允许写入与改名」 */
        fun setAllowWriteContent(allow: Boolean) {
            updatePolicy { it.copy(allowWriteContent = allow) }
        }

        /** 改「允许删除文件」 */
        fun setAllowDelete(allow: Boolean) {
            updatePolicy { it.copy(allowDelete = allow) }
        }

        /** 改「允许系统级操作」 */
        fun setAllowSystem(allow: Boolean) {
            updatePolicy { it.copy(allowSystem = allow) }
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
                        _state.update { it.copy(sessionCount = 0) }
                        onDone(true)
                    }.onFailure { onDone(false) }
            }
        }

        private fun updatePolicy(transform: (AgentPolicy) -> AgentPolicy) {
            viewModelScope.launch {
                val next = transform(_state.value.policy)
                runCatching { policyStore.save(next) }
                    .onSuccess { _state.update { it.copy(policy = next) } }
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
            /** 对话会话数 */
            val sessionCount: Int = 0,
            /** 是否已读完配置 */
            val loaded: Boolean = false,
        ) {
            /** 当前默认人格（人格入口那一行的说明） */
            val defaultPersona get() = personaBook.resolve()
        }
    }
