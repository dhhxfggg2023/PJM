package com.dhhxfggg.pjm.domain.ai.gate

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 策略的 DataStore：**进程级单例**。
 *
 * 理由与 [com.dhhxfggg.pjm.domain.ai.AiSettings] 里那个完全一样：
 * DataStore 对同一个文件只允许一个活跃实例，
 * 放在类里 `PreferenceDataStoreFactory.create` 就是「每 new 一个实例多一个 DataStore」，
 * 第二个会抛 `There are multiple DataStores active for the same file` 当场崩。
 *
 * 损坏处理器同理必须挂：策略流是 AI 闸门与设置页的上游，
 * `CorruptionException` 是普通异常，抛出去就是闪退。
 * 降级成默认策略 = 「只允许读元数据、不允许读日志」——
 * 这是**更严**的一档，降级方向本身也是安全的。
 */
private val Context.aiPolicyDataStore by preferencesDataStore(
    name = "ai_policy",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 约束范围的持久化。
 *
 * 第一阶段只有两个开关：
 *  - 允许 AI 读资源柜元数据（默认开）
 *  - 允许 AI 读应用日志（默认关 —— 日志里有文件名与绝对路径）
 *
 * 用独立文件而不是应用的设置库：AI 配置的读写时机跟界面设置不同，
 * 混在一起会让「恢复出厂设置」把 AI 配置一起清掉。
 */
@Singleton
class AgentPolicyStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiPolicyDataStore

        /** 当前策略 */
        val policy: Flow<AgentPolicy> =
            dataStore.data.map { prefs ->
                AgentPolicy(
                    allowReadMeta = prefs[KEY_ALLOW_READ_META] ?: true,
                    allowReadContent = prefs[KEY_ALLOW_READ_CONTENT] ?: false,
                    allowSettings = prefs[KEY_ALLOW_SETTINGS] ?: true,
                    allowWriteContent = prefs[KEY_ALLOW_WRITE] ?: true,
                    allowDelete = prefs[KEY_ALLOW_DELETE] ?: true,
                    allowSystem = prefs[KEY_ALLOW_SYSTEM] ?: true,
                )
            }

        /** 读一次策略 */
        suspend fun load(): AgentPolicy = policy.first()

        /** 保存策略 */
        suspend fun save(policy: AgentPolicy) {
            dataStore.edit { prefs ->
                prefs[KEY_ALLOW_READ_META] = policy.allowReadMeta
                prefs[KEY_ALLOW_READ_CONTENT] = policy.allowReadContent
                prefs[KEY_ALLOW_SETTINGS] = policy.allowSettings
                prefs[KEY_ALLOW_WRITE] = policy.allowWriteContent
                prefs[KEY_ALLOW_DELETE] = policy.allowDelete
                prefs[KEY_ALLOW_SYSTEM] = policy.allowSystem
            }
        }

        companion object {
            private val KEY_ALLOW_READ_META = booleanPreferencesKey("allow_read_meta")
            private val KEY_ALLOW_READ_CONTENT = booleanPreferencesKey("allow_read_content")
            private val KEY_ALLOW_SETTINGS = booleanPreferencesKey("allow_settings")
            private val KEY_ALLOW_WRITE = booleanPreferencesKey("allow_write_content")
            private val KEY_ALLOW_DELETE = booleanPreferencesKey("allow_delete")
            private val KEY_ALLOW_SYSTEM = booleanPreferencesKey("allow_system")
        }
    }
