package com.dhhxfggg.pjm.domain.ai.gate

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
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
 * 授权范围的持久化。
 *
 * 三个开关（读 / 改 / 删），见 [AgentPolicy] 的分组说明。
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
                    allowRead = prefs[KEY_ALLOW_READ] ?: legacyAny(prefs, KEY_LEGACY_READ, default = true),
                    allowModify = prefs[KEY_ALLOW_MODIFY] ?: legacyAny(prefs, KEY_LEGACY_MODIFY, default = true),
                    allowDelete = prefs[KEY_ALLOW_DELETE] ?: legacyAny(prefs, KEY_LEGACY_DELETE, default = true),
                    // 联网是新增的一档：老用户没有这个键，默认开（与其它三档一致）。
                    allowSearch = prefs[KEY_ALLOW_SEARCH] ?: true,
                )
            }

        /** 读一次策略 */
        suspend fun load(): AgentPolicy = policy.first()

        /**
         * 用户勾选过「始终允许」的工具名集合。
         *
         * ### 为什么按工具名，而不是按动作类别
         * 用户说「授权了就别一直问」时，他脑子里是**这一个操作**（比如「读取日志」），
         * 不是「所有写操作」。按类别放行等于一口气放开删文件，太宽；
         * 按工具名记，粒度刚好——同一个工具以后不问，新工具出现仍然问。
         *
         * ### 为什么是 DataSet 而不是布尔开关
         * 每一条都是用户明确点过「始终允许」的，逐条可撤销（见设置页的清除入口）。
         */
        val alwaysAllowed: Flow<Set<String>> =
            dataStore.data.map { prefs -> prefs[KEY_ALWAYS_ALLOWED].orEmpty() }

        /** 这个工具是否已被用户设为「始终允许」 */
        suspend fun isAlwaysAllowed(toolName: String): Boolean = toolName in alwaysAllowed.first()

        /** 记住「以后这个工具不用再问」 */
        suspend fun rememberAlways(toolName: String) {
            dataStore.edit { prefs ->
                prefs[KEY_ALWAYS_ALLOWED] = (prefs[KEY_ALWAYS_ALLOWED].orEmpty() + toolName)
            }
        }

        /** 撤销所有「始终允许」的授权 */
        suspend fun clearAlwaysAllowed() {
            dataStore.edit { prefs -> prefs.remove(KEY_ALWAYS_ALLOWED) }
        }

        /** 保存策略 */
        suspend fun save(policy: AgentPolicy) {
            dataStore.edit { prefs ->
                prefs[KEY_ALLOW_READ] = policy.allowRead
                prefs[KEY_ALLOW_MODIFY] = policy.allowModify
                prefs[KEY_ALLOW_DELETE] = policy.allowDelete
                prefs[KEY_ALLOW_SEARCH] = policy.allowSearch
                // 六个旧键写完后清掉：读的一侧只认新键，
                // 留着只会让后来人以为它们还有效
                (KEY_LEGACY_READ + KEY_LEGACY_MODIFY + KEY_LEGACY_DELETE).forEach { prefs.remove(it) }
            }
        }

        companion object {
            private val KEY_ALWAYS_ALLOWED = stringSetPreferencesKey("always_allowed_tools")
            private val KEY_ALLOW_READ = booleanPreferencesKey("allow_read")
            private val KEY_ALLOW_MODIFY = booleanPreferencesKey("allow_modify")
            private val KEY_ALLOW_DELETE = booleanPreferencesKey("allow_delete")
            private val KEY_ALLOW_SEARCH = booleanPreferencesKey("allow_search")

            /**
             * v1 的六个细分开关，按新分组归类。
             *
             * 合并规则：**任一为开就算开**。
             * 原来默认全开，若按「全开才算开」合并，一个只关过「改设置」的用户
             * 升级后会发现读内容也被一起关掉了 —— 凭升级改用户设置，不能这么干。
             */
            private val KEY_LEGACY_READ =
                listOf(
                    booleanPreferencesKey("allow_read_meta"),
                    booleanPreferencesKey("allow_read_content"),
                )
            private val KEY_LEGACY_MODIFY =
                listOf(
                    booleanPreferencesKey("allow_settings"),
                    booleanPreferencesKey("allow_write_content"),
                )
            private val KEY_LEGACY_DELETE =
                listOf(
                    booleanPreferencesKey("allow_delete"),
                    booleanPreferencesKey("allow_system"),
                )

            /** 旧键里任一为开即为开；一个都没写过则回落到默认值 */
            private fun legacyAny(
                prefs: androidx.datastore.preferences.core.Preferences,
                keys: List<androidx.datastore.preferences.core.Preferences.Key<Boolean>>,
                default: Boolean,
            ): Boolean {
                val written = keys.mapNotNull { prefs[it] }
                return if (written.isEmpty()) default else written.any { it }
            }
        }
    }
