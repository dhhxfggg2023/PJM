package com.dhhxfggg.pjm.domain.ai.gate

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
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
 * DataStore 对同一个文件只允许一个活跃实例。放在类里 `create` 就是
 * 「每 new 一个实例多一个 DataStore」，第二个会抛
 * `There are multiple DataStores active for the same file` 当场崩。
 *
 * 损坏处理器同理必须挂：策略流是 AI 闸门与设置页的上游，
 * `CorruptionException` 是普通异常，抛出去就是闪退。
 * 降级成默认策略 = 四档全部拒绝 —— 这是**更严**的一档，降级方向本身也是安全的。
 */
private val Context.aiPolicyDataStore by contextScopedDataStore(
    name = "ai_policy",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 授权范围的持久化。
 *
 * ### 落库格式
 * 四档各一个字符串键，值就是 [AgentPolicy.Access] 的枚举名。
 * 用字符串而不是布尔：三档塞不进布尔，而「两个布尔表示三态」
 * （allow + ask）正是上一版又杂又乱的根源 —— 允许/询问/拒绝要靠两个开关的组合去表达，
 * 其中还有一格（允许=false 且 询问=true）根本没有意义。
 *
 * ### 老数据的迁移方向
 * v1/v2 有 8 个布尔键。这里按「新键优先、老键兜底」读：
 *  - 老键 `allow_x = false` → 拒绝；
 *  - `allow_x = true` 且 `ask_x = true` → 每次询问；
 *  - `allow_x = true` 且 `ask_x = false` → 允许；
 *  - **一个键都没写过**（全新安装）→ 四档全部拒绝。
 *
 * 最后一条是这次改版的**产品规则**：新用户默认全关，能力必须被明确打开。
 * 所以兜底默认值从 `true` 改成了「拒绝」，并且不再沿用老版本「默认允许读取」的设定。
 */
@Singleton
class AgentPolicyStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiPolicyDataStore

        /** 当前策略 */
        val policy: Flow<AgentPolicy> = dataStore.data.map { it.toPolicy() }

        /** 读一次策略 */
        suspend fun load(): AgentPolicy = policy.first()

        /** 保存策略 */
        suspend fun save(policy: AgentPolicy) {
            dataStore.edit { prefs ->
                prefs.writePolicy(policy)
            }
        }

        /**
         * 在写事务内改一项策略。
         *
         * ### 为什么不用「读一次 → 变换 → save」
         * 那是先读后写的两步操作：两次快速点击之间，第一次的写入还没被读回，
         * 第二次就拿着旧快照把第一次覆盖掉了。这里把「读最新值 + 变换 + 写回」
         * 放进同一个 [edit] 事务，两次操作天然串行，不会互相吃掉。
         */
        suspend fun mutate(transform: (AgentPolicy) -> AgentPolicy) {
            dataStore.edit { prefs ->
                prefs.writePolicy(transform(prefs.toPolicy()))
            }
        }

        companion object {
            // 新键：值为 Access 的枚举名
            private val KEY_READ = stringPreferencesKey("access_read")
            private val KEY_MODIFY = stringPreferencesKey("access_modify")
            private val KEY_DELETE = stringPreferencesKey("access_delete")
            private val KEY_SEARCH = stringPreferencesKey("access_search")

            // ---- 老键（只读，写完即清）----
            private val KEY_ALLOW_READ = booleanKey("allow_read")
            private val KEY_ALLOW_MODIFY = booleanKey("allow_modify")

            /**
             * 「允许删除」的老键带 v2 后缀。
             *
             * 更早还有一组「细分开关」也叫 `allow_delete`，两个语义共用同一个键名时，
             * 写新值紧接着清旧键会把刚写进去的值当场删掉 —— 用户关掉这一项永远不生效。
             */
            private val KEY_ALLOW_DELETE = booleanKey("allow_delete_v2")
            private val KEY_ALLOW_SEARCH = booleanKey("allow_search")
            private val KEY_ASK_READ = booleanKey("ask_before_read")
            private val KEY_ASK_MODIFY = booleanKey("ask_before_modify")
            private val KEY_ASK_SEARCH = booleanKey("ask_before_search")
            private val KEY_ASK_DELETE = booleanKey("ask_before_delete")

            /**
             * 更早一版（v1）的六个细分开关，按新分组归类。
             *
             * 合并规则：**任一为开就算开**。
             * 那一版默认全开，若按「全开才算开」合并，一个只关过「改设置」的用户
             * 升级后会发现读内容也被一起关掉了 —— 凭升级改用户设置，不能这么干。
             */
            private val LEGACY_READ = listOf(booleanKey("allow_read_meta"), booleanKey("allow_read_content"))
            private val LEGACY_MODIFY = listOf(booleanKey("allow_settings"), booleanKey("allow_write_content"))
            private val LEGACY_DELETE = listOf(booleanKey("allow_delete"), booleanKey("allow_system"))

            private val ALL_OLD_KEYS =
                listOf(
                    KEY_ALLOW_READ,
                    KEY_ALLOW_MODIFY,
                    KEY_ALLOW_DELETE,
                    KEY_ALLOW_SEARCH,
                    KEY_ASK_READ,
                    KEY_ASK_MODIFY,
                    KEY_ASK_SEARCH,
                    KEY_ASK_DELETE,
                ) + LEGACY_READ + LEGACY_MODIFY + LEGACY_DELETE

            private fun booleanKey(name: String) =
                androidx.datastore.preferences.core
                    .booleanPreferencesKey(name)

            private fun Preferences.toPolicy(): AgentPolicy =
                AgentPolicy(
                    read = accessFor(this, KEY_READ, KEY_ALLOW_READ, KEY_ASK_READ, LEGACY_READ),
                    modify = accessFor(this, KEY_MODIFY, KEY_ALLOW_MODIFY, KEY_ASK_MODIFY, LEGACY_MODIFY),
                    // 删除不看「要不要问」：它永远要问，只分「问」和「拒绝」
                    delete = accessFor(this, KEY_DELETE, KEY_ALLOW_DELETE, null, LEGACY_DELETE),
                    search = accessFor(this, KEY_SEARCH, KEY_ALLOW_SEARCH, KEY_ASK_SEARCH, emptyList()),
                )

            /**
             * 一档的读取：新键 → 老的 allow/ask 布尔 → 老 v1 细分键 → **拒绝**。
             *
             * @param askKey null 表示这一档不吃「要不要问」这个维度（删除）
             */
            private fun accessFor(
                prefs: Preferences,
                key: Preferences.Key<String>,
                allowKey: Preferences.Key<Boolean>,
                askKey: Preferences.Key<Boolean>?,
                legacyKeys: List<Preferences.Key<Boolean>>,
            ): AgentPolicy.Access {
                prefs[key]?.let { return AgentPolicy.Access.parse(it) }
                val legacyWritten = legacyKeys.mapNotNull { prefs[it] }
                val allow = prefs[allowKey] ?: legacyWritten.any { it }.takeIf { legacyWritten.isNotEmpty() }
                // 全新安装：什么键都没有 → 拒绝
                if (allow == null) return AgentPolicy.Access.Deny
                if (!allow) return AgentPolicy.Access.Deny
                val ask = askKey?.let { prefs[it] } ?: false
                return if (ask) AgentPolicy.Access.Ask else AgentPolicy.Access.Allow
            }

            private fun androidx.datastore.preferences.core.MutablePreferences.writePolicy(policy: AgentPolicy) {
                this[KEY_READ] = policy.read.name
                this[KEY_MODIFY] = policy.modify.name
                this[KEY_DELETE] = policy.delete.name
                this[KEY_SEARCH] = policy.search.name
                // 老键写完后清掉：读的一侧不再看它们，
                // 留着只会让后来人以为它们还有效
                ALL_OLD_KEYS.forEach { remove(it) }
            }
        }
    }
