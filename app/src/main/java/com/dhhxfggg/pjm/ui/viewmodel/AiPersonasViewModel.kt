package com.dhhxfggg.pjm.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaCodec
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 人格库页的状态层。
 *
 * ### 写操作一律以**磁盘最新值**为基准
 * 这是实测丢掉一份人格换来的规则：不要拿 `_state.value.book` 当基准再整本写回。
 * `_state` 的初始值是**出厂那一本（只有 1 份）**，而 `refresh()` 是异步的 ——
 * 它还没跑完时点任何写操作，写回的就是「出厂 1 份 + 本次改动」，
 * 磁盘上其余人格被整本覆盖。所以每个写操作都下沉成
 * [AiPersonaStore.mutate]（在 `dataStore.edit` 事务里读最新值再变换）。
 *
 * 内存状态只负责**显示**，不再承担「写回的基准」这个职责。
 *
 * ### 为什么删除要防「删到一个不剩」
 * 一份不剩时聊天就没有 system prompt 了 —— 那是最糟的降级：
 * 模型会丢掉「你是 PJM 的资源柜助手」这个身份，但界面看起来一切正常。
 * 所以约束放在这里（存储层之上、界面之下）：**至少保留一份**。
 */
@HiltViewModel
class AiPersonasViewModel
    @Inject
    constructor(
        private val store: AiPersonaStore,
    ) : ViewModel() {
        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state.asStateFlow()

        init {
            refresh()
        }

        /** 重新读人格库 */
        fun refresh() {
            viewModelScope.launch {
                val book = store.load()
                _state.update { it.copy(book = book, loaded = true) }
            }
        }

        /**
         * 新建一份空白人格（或复用一份已有的空白人格）。
         *
         * ### 为什么要复用
         * 「新建 → 什么都没写 → 返回」是很常见的操作（只是想看看这页有什么）。
         * 每次都真的追加一份，列表里就会堆起一串一模一样的「未命名」——
         * 实测连续点两次就有了两条空人格，用户既分不清也没法删得干净
         * （删除还要逐条确认）。
         *
         * 所以：**已经有空白人格时直接打开它**，不再追加新的。
         * 「空白」判据用 [AiPersona.isBlank]（没有风格也没有硬规则），
         * 名字不算内容 —— 只填了名字的人是打算用它的，不该被当成空壳复用。
         *
         * @param onAdded 落库成功后回调要打开的人格 id —— 界面拿它直接进详情页。
         */
        fun add(onAdded: (String) -> Unit = {}) {
            viewModelScope.launch {
                var targetId: String? = null
                val next =
                    store.mutate { current ->
                        // 复用现有空白人格；没有才新建。
                        // 判据在事务内用最新值，避免「界面上看到的不等于磁盘上的」。
                        val reusable = current.personas.firstOrNull { it.isBlank && it.name.isBlank() }
                        if (reusable != null) {
                            targetId = reusable.id
                            current
                        } else {
                            val fresh = AiPersona(id = newId())
                            targetId = fresh.id
                            current.copy(personas = current.personas + fresh)
                        }
                    }
                _state.update { it.copy(book = next) }
                targetId?.let(onAdded)
            }
        }

        /**
         * 改一份人格的正文（名字 / 风格 / 硬规则）。
         *
         * 三者一起写：这是**同一次编辑**的三个字段，
         * 分三次写会出现「名字存了、正文没存」的中间态。
         */
        fun saveBody(
            id: String,
            name: String,
            persona: String,
            hardRules: List<String>,
        ) {
            viewModelScope.launch {
                val next =
                    store.mutate { current ->
                        current.copy(
                            personas =
                                current.personas.map { existing ->
                                    if (existing.id == id) {
                                        existing.copy(
                                            name = name.trim(),
                                            persona = persona.trim(),
                                            hardRules = hardRules.map { it.trim() }.filter { it.isNotEmpty() },
                                        )
                                    } else {
                                        existing
                                    }
                                },
                        )
                    }
                _state.update { it.copy(book = next) }
            }
        }

        /** 设为默认人格 */
        fun setDefault(id: String) {
            viewModelScope.launch {
                val next =
                    store.mutate { current ->
                        if (current.personas.none { it.id == id }) {
                            current
                        } else {
                            current.copy(defaultId = id)
                        }
                    }
                _state.update { it.copy(book = next) }
            }
        }

        /**
         * 删除一份人格。
         *
         * 删掉的正好是默认人格时，默认指针落到剩下的第一份 ——
         * 不留一个指向已删条目的悬空指针（那会让 [AiPersonaBook.resolve] 每次都走兜底）。
         *
         * @param onDone 回调结果：false = 不允许删（只剩一份）
         */
        fun delete(
            id: String,
            onDone: (Boolean) -> Unit = {},
        ) {
            viewModelScope.launch {
                var allowed = true
                val next =
                    store.mutate { current ->
                        // 判据在事务内用**最新值**：界面上看到两份、
                        // 而磁盘上已经被别处删到只剩一份时，这里必须拒绝。
                        if (current.personas.size <= 1) {
                            allowed = false
                            current
                        } else {
                            val remaining = current.personas.filterNot { it.id == id }
                            val nextDefault =
                                if (current.defaultId == id) remaining.first().id else current.defaultId
                            current.copy(personas = remaining, defaultId = nextDefault)
                        }
                    }
                _state.update { it.copy(book = next) }
                onDone(allowed)
            }
        }

        /** 界面状态 */
        data class UiState(
            /** 全部人格 + 默认指针 */
            val book: AiPersonaBook = AiPersonaBook.INITIAL,
            /** 是否已读完 */
            val loaded: Boolean = false,
        ) {
            /** 按 id 找一份人格；被删掉时返回 null（界面回列表层） */
            fun personaOf(id: String): AiPersona? = book.find(id)
        }

        companion object {
            /** 新建人格的 id */
            fun newId(): String = AiPersonaCodec.newId()
        }
    }
