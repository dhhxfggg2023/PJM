package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.aiToolPrefsDataStore by contextScopedDataStore(
    name = "ai_tools",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 逐个能力的开关：**用户手停用的那一份名单**。
 *
 * ### 为什么在动作类别之外还要有它
 * 授权范围是按类别裁决的（读 / 改 / 删 / 联网）。它回答的是
 * 「这一类动作能不能做」，回答不了「这一类里某一件我不想让它做」——
 * 比如用户想让 AI 能改名，但不愿意它能删重（两者都在修改类之外，
 * 而删除本身是不可逆的）。类别粒度到这个份上是设计上的正确取舍，
 * 但用户手里仍需要一个**更窄**的阀门。
 *
 * ### 停用必须是硬拒绝，不能只是「不放进清单」
 * 清单只是提示，模型本来就可能报一个不在清单里的名字
 * （见 [AiToolRegistry.toolSpecsJson] 的注释）。只从清单里拿掉，
 * 模型换一种说法照样能调起来 —— 那就成了「设置页关着、实际还在跑」。
 * 所以真正的拦截点在闸门：[com.dhhxfggg.pjm.domain.ai.gate.PolicyGate]
 * 拿到这份名单后直接拒绝，并且**优先于**类别裁决。
 *
 * ### 存的是名字而不是对象
 * 能力由包注册、包可以整体卸载。按名字存的好处是：某个包被卸载后，
 * 它留下的名字是一条无害的死数据（不会误伤别的同名能力，因为能力名全局唯一）；
 * 而重装同一个包时，用户上次的停用选择**自动恢复**。
 */
@Singleton
class ToolPreferencesStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiToolPrefsDataStore

        /** 被停用的能力名集合（热流：设置页改一下，闸门下一次装配就读到） */
        val disabled: Flow<Set<String>> = dataStore.data.map { it[KEY_DISABLED].orEmpty() }

        /** 读一次停用名单 */
        suspend fun loadDisabled(): Set<String> = disabled.first()

        /**
         * 授权策略的单调代数：每次真正停用某个能力时 +1，并且持久化。
         *
         * ChatService 只在一轮开始时读停用名单，因此「停用 → 下一轮开始前又启用」
         * 会绕过事后的撤销。代数让任何一次停用都留下不可撤销的痕迹：
         * 下一轮看到代数变化就清空旧会话授权，即使能力已经重新启用。
         */
        val policyEpoch: Flow<Long> = dataStore.data.map { it[KEY_POLICY_EPOCH] ?: 0L }

        suspend fun loadPolicyEpoch(): Long = policyEpoch.first()

        /**
         * 改一个能力的开关。
         *
         * 在写事务里读最新值再改：连续快速点两个开关时，
         * 拿界面快照整份写回会让先点的那一次被后点的覆盖掉。
         */
        suspend fun setEnabled(
            name: String,
            enabled: Boolean,
        ) {
            if (name.isBlank()) return
            dataStore.edit { prefs ->
                val current = prefs[KEY_DISABLED].orEmpty()
                prefs[KEY_DISABLED] = if (enabled) current - name else current + name
                if (!enabled) prefs[KEY_POLICY_EPOCH] = (prefs[KEY_POLICY_EPOCH] ?: 0L) + 1L
            }
        }

        /** 全部恢复（设置页的「全部启用」） */
        suspend fun enableAll() {
            dataStore.edit { prefs ->
                val hadDisabled = !prefs[KEY_DISABLED].isNullOrEmpty()
                prefs.remove(KEY_DISABLED)
                // 恢复启用也必须推进策略代数，与「任何停用路径都失效旧授权」保持一致
                if (hadDisabled) prefs[KEY_POLICY_EPOCH] = (prefs[KEY_POLICY_EPOCH] ?: 0L) + 1L
            }
        }

        private companion object {
            val KEY_DISABLED = stringSetPreferencesKey("disabled_tools")
            val KEY_POLICY_EPOCH = longPreferencesKey("policy_epoch")
        }
    }
