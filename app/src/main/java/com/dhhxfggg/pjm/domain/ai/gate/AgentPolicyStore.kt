package com.dhhxfggg.pjm.domain.ai.gate

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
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
private val Context.aiPolicyDataStore by contextScopedDataStore(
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
                    // 「要不要问一次」是新增的档位。老用户没有这些键，
                    // 默认值按 [AgentPolicy] 的定义走（读静默、改/删/联网问一次）。
                    askBeforeRead = prefs[KEY_ASK_READ] ?: false,
                    askBeforeModify = prefs[KEY_ASK_MODIFY] ?: true,
                    askBeforeSearch = prefs[KEY_ASK_SEARCH] ?: true,
                    askBeforeDelete = prefs[KEY_ASK_DELETE] ?: true,
                )
            }

        /** 读一次策略 */
        suspend fun load(): AgentPolicy = policy.first()

        /** 保存策略 */
        suspend fun save(policy: AgentPolicy) {
            dataStore.edit { prefs ->
                prefs[KEY_ALLOW_READ] = policy.allowRead
                prefs[KEY_ALLOW_MODIFY] = policy.allowModify
                prefs[KEY_ALLOW_DELETE] = policy.allowDelete
                prefs[KEY_ALLOW_SEARCH] = policy.allowSearch
                prefs[KEY_ASK_READ] = policy.askBeforeRead
                prefs[KEY_ASK_MODIFY] = policy.askBeforeModify
                prefs[KEY_ASK_SEARCH] = policy.askBeforeSearch
                prefs[KEY_ASK_DELETE] = policy.askBeforeDelete
                // 旧键写完后清掉：读的一侧只认新键，
                // 留着只会让后来人以为它们还有效
                (KEY_LEGACY_READ + KEY_LEGACY_MODIFY + KEY_LEGACY_DELETE).forEach { prefs.remove(it) }
            }
        }

        /**
         * 在写事务内改一项策略。
         *
         * ### 为什么不用「读一次 → 变换 → save」
         * 那是先读后写的两步操作：两次快速开关之间，第一次的写入还没被读回，
         * 第二次就拿着旧快照把第一次覆盖掉了。这里把「读最新值 + 变换 + 写回」
         * 放进同一个 [edit] 事务，两次操作天然串行，不会互相吃掉。
         */
        suspend fun mutate(transform: (AgentPolicy) -> AgentPolicy) {
            dataStore.edit { prefs ->
                val current =
                    AgentPolicy(
                        allowRead = prefs[KEY_ALLOW_READ] ?: legacyAny(prefs, KEY_LEGACY_READ, default = true),
                        allowModify = prefs[KEY_ALLOW_MODIFY] ?: legacyAny(prefs, KEY_LEGACY_MODIFY, default = true),
                        allowDelete = prefs[KEY_ALLOW_DELETE] ?: legacyAny(prefs, KEY_LEGACY_DELETE, default = true),
                        allowSearch = prefs[KEY_ALLOW_SEARCH] ?: true,
                        askBeforeRead = prefs[KEY_ASK_READ] ?: false,
                        askBeforeModify = prefs[KEY_ASK_MODIFY] ?: true,
                        askBeforeSearch = prefs[KEY_ASK_SEARCH] ?: true,
                        askBeforeDelete = prefs[KEY_ASK_DELETE] ?: true,
                    )
                val next = transform(current)
                prefs[KEY_ALLOW_READ] = next.allowRead
                prefs[KEY_ALLOW_MODIFY] = next.allowModify
                prefs[KEY_ALLOW_DELETE] = next.allowDelete
                prefs[KEY_ALLOW_SEARCH] = next.allowSearch
                prefs[KEY_ASK_READ] = next.askBeforeRead
                prefs[KEY_ASK_MODIFY] = next.askBeforeModify
                prefs[KEY_ASK_SEARCH] = next.askBeforeSearch
                prefs[KEY_ASK_DELETE] = next.askBeforeDelete
                (KEY_LEGACY_READ + KEY_LEGACY_MODIFY + KEY_LEGACY_DELETE).forEach { prefs.remove(it) }
            }
        }

        companion object {
            private val KEY_ALLOW_READ = booleanPreferencesKey("allow_read")
            private val KEY_ALLOW_MODIFY = booleanPreferencesKey("allow_modify")

            /**
             * 「允许删除」的键带 v2 后缀。
             *
             * v1 就有一个同名的 `allow_delete`，而它是**旧细分开关**之一。
             * 两个语义共用同一个键名时，[save] 写完新值紧接着清理旧键，
             * 会把刚写进去的值当场删掉 —— 用户关掉这一项永远不生效。
             * 带上后缀之后新键与旧键是两个键，迁移逻辑才能各管各的。
             */
            private val KEY_ALLOW_DELETE = booleanPreferencesKey("allow_delete_v2")
            private val KEY_ALLOW_SEARCH = booleanPreferencesKey("allow_search")

            // 「要不要问一次」四个档位
            private val KEY_ASK_READ = booleanPreferencesKey("ask_before_read")
            private val KEY_ASK_MODIFY = booleanPreferencesKey("ask_before_modify")
            private val KEY_ASK_SEARCH = booleanPreferencesKey("ask_before_search")
            private val KEY_ASK_DELETE = booleanPreferencesKey("ask_before_delete")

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
