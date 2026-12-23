package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天上下文经济性预算（O6）。
 *
 * 三档由用户按流量/费用自行选择：
 * - [Mode.ECONOMY]：历史预算固定 16K token，省流；
 * - [Mode.STANDARD]：历史预算固定 32K token（默认，避免长对话账单失控）；
 * - [Mode.FOLLOW_WINDOW]：跟随当前模型窗口的 75%，但仍受 [ABSOLUTE_HISTORY_CAP] 封顶。
 *
 * 预算只作用于「历史消息」，system 提示词、本轮提问与最终硬上限 [RequestBudget] 不受影响。
 * 未声明窗口的模型在三档下都不按 token 裁（等于 0 = 不裁），与既有行为一致。
 */
object ChatContextBudget {
    enum class Mode(
        val key: String,
    ) {
        ECONOMY("economy"),
        STANDARD("standard"),
        FOLLOW_WINDOW("follow_window"),
        ;

        companion object {
            fun of(key: String?): Mode = entries.firstOrNull { it.key == key } ?: STANDARD
        }
    }

    const val ECONOMY_TOKENS = 16_384
    const val STANDARD_TOKENS = 32_768
    const val FOLLOW_WINDOW_RATIO_NUMERATOR = 3
    const val FOLLOW_WINDOW_RATIO_DENOMINATOR = 4

    /** 即便是 1M 窗口也不把整段历史塞进请求（成本与延迟保护） */
    const val ABSOLUTE_HISTORY_CAP = 128_000

    fun historyBudget(
        mode: Mode,
        contextWindow: Int?,
    ): Int {
        val window = contextWindow?.takeIf { it > 0 } ?: return 0
        return when (mode) {
            Mode.ECONOMY -> ECONOMY_TOKENS
            Mode.STANDARD -> STANDARD_TOKENS
            Mode.FOLLOW_WINDOW ->
                (window.toLong() * FOLLOW_WINDOW_RATIO_NUMERATOR / FOLLOW_WINDOW_RATIO_DENOMINATOR)
                    .coerceAtMost(ABSOLUTE_HISTORY_CAP.toLong())
                    .toInt()
        }
    }
}

/** 上下文中经济性预算的 DataStore 单例；与 [AiProviderStore] 同进程唯一实例。 */
private val Context.chatContextBudgetDataStore by contextScopedDataStore(
    name = "chat_context_budget",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

@Singleton
class ChatContextBudgetStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.chatContextBudgetDataStore

        private val scope = CoroutineScope(SupervisorJob())
        private val _mode = MutableStateFlow(ChatContextBudget.Mode.STANDARD)

        /** 当前档位的热流；[saveMode] 会同步更新它，界面与 [loadMode] 读同一份事实。 */
        val mode: StateFlow<ChatContextBudget.Mode> = _mode.asStateFlow()

        init {
            scope.launch {
                dataStore.data.collect { prefs -> _mode.value = ChatContextBudget.Mode.of(prefs[KEY_MODE]) }
            }
        }

        suspend fun loadMode(): ChatContextBudget.Mode = dataStore.data.map { prefs -> ChatContextBudget.Mode.of(prefs[KEY_MODE]) }.first()

        /**
         * 同步更新内存档位，并把写盘排进 DataStore 事务队列。
         *
         * 返回 [Job]：UI 回调可直接触发；需要与「写完之后再读」严格排序的调用方（如测试）可 `join()`。
         */
        fun saveMode(mode: ChatContextBudget.Mode): kotlinx.coroutines.Job {
            _mode.update { mode }
            return scope.launch { dataStore.edit { prefs -> prefs[KEY_MODE] = mode.key } }
        }

        companion object {
            private val KEY_MODE = stringPreferencesKey("mode")
        }
    }
