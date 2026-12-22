package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AI 提供方档案的 DataStore：**进程级单例**。
 *
 * 理由与 [com.dhhxfggg.pjm.domain.ai.AiSettings] 那个完全一样：
 * DataStore 对同一文件只允许一个活跃实例。
 *
 * 损坏处理器不是可选项：读不懂的文件会抛
 * [androidx.datastore.core.CorruptionException]（普通异常），
 * 而 [profiles] 是所有 AI 界面的上游流 —— 一抛就是闪退。
 * 降级成空档案后，用户看到的是「还没添加服务」，重新配一次即可，
 * 而不是应用打不开。
 */
private val Context.aiProvidersDataStore by contextScopedDataStore(
    name = "ai_providers",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 提供方档案的持久化。
 *
 * ### 存储格式
 * 整个列表序列化成**一条 JSON** 存进 DataStore。
 * 为什么不一条一个 key：档案之间有「当前用哪个」的指针关系，
 * 拆成多条 key 就会出现「指针指向的档案不存在」的中间态。
 * 一条 JSON 改一次写，天然原子。
 *
 * ### 为什么 Key 不在这里
 * API Key 进 [AiCredentialStore]（AndroidKeyStore 加密），**按档案 id 分开存**。
 * 这样切换服务不会串 Key，删一份档案也能精确删掉它的 Key。
 */
@Singleton
class AiProviderStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiProvidersDataStore

        /** 全部档案 */
        val profiles: Flow<List<AiProviderProfile>> =
            dataStore.data.map { prefs -> decodeProfiles(prefs[KEY_PROFILES]) }

        /** 当前选中的档案 id */
        val activeId: Flow<String?> =
            dataStore.data.map { prefs -> prefs[KEY_ACTIVE_ID]?.takeIf { it.isNotBlank() } }

        /** 读一次全部档案 */
        suspend fun load(): List<AiProviderProfile> = profiles.first()

        /** 读一次当前选中的档案 id */
        suspend fun loadActiveId(): String? = activeId.first()

        /**
         * 当前生效的档案。
         *
         * ### 为什么有「回退到第一份可用档案」
         * 指针可能指向一份被删掉或停用的档案（用户删了当前用的那一份）。
         * 这时如果直接返回 null，聊天页会说「没配置 AI 服务」——
         * 但用户明明配过。回退到第一份**可用**的档案才符合直觉。
         */
        suspend fun loadActive(): AiProviderProfile? {
            val all = load()
            val id = loadActiveId()
            return all.firstOrNull { it.id == id && it.enabled && it.isComplete }
                ?: all.firstOrNull { it.enabled && it.isComplete }
        }

        /**
         * 当前生效档案的可观察流：与 [loadActive] 同一判据，但随 DataStore 变化持续更新。
         * 设置首页摘要等只读消费者订阅它，不再各自缓存一次性快照。
         */
        val active: Flow<AiProviderProfile?> =
            combine(profiles, activeId) { all, id ->
                all.firstOrNull { it.id == id && it.enabled && it.isComplete }
                    ?: all.firstOrNull { it.enabled && it.isComplete }
            }

        /**
         * 是否有可用的服务配置。
         *
         * 与 [loadActive] 同一条判据 —— 「配没配好」只有一个所有者，
         * 两处各判一次迟早会出现「聊天页说配好了、实际调不通」。
         */
        suspend fun isConfigured(): Boolean = loadActive() != null

        /** 保存全部档案（整份替换） */
        suspend fun saveAll(list: List<AiProviderProfile>) {
            dataStore.edit { prefs ->
                if (list.isEmpty()) {
                    prefs.remove(KEY_PROFILES)
                } else {
                    prefs[KEY_PROFILES] = AiProviderCodec.encode(list)
                }
            }
        }

        /**
         * 原子地改整份档案列表：**读最新值 → 变换 → 写回**，全在一次 `edit` 事务里。
         *
         * ### 为什么不能「load() 之后 saveAll()」
         * 那是两次独立的 DataStore 操作，中间的间隙里另一次写可能已经落盘 ——
         * 后写的把先写的整份覆盖掉。两处同时改（比如「自动识别模型」还在跑，
         * 用户又点了「设为当前」）就会丢改动，而且**没有任何报错**。
         *
         * 与 [AiPersonaStore.mutate] 是同一个理由：把读改写收进一个事务，
         * 「基准过期」这个问题从结构上消失。
         *
         * @return 实际写回的那一份列表
         */
        suspend fun mutate(transform: (List<AiProviderProfile>) -> List<AiProviderProfile>): List<AiProviderProfile> {
            var result: List<AiProviderProfile> = emptyList()
            dataStore.edit { prefs ->
                val current = decodeProfiles(prefs[KEY_PROFILES])
                val next = transform(current)
                result = next
                if (next.isEmpty()) {
                    prefs.remove(KEY_PROFILES)
                } else {
                    prefs[KEY_PROFILES] = AiProviderCodec.encode(next)
                }
            }
            return result
        }

        /** 新增一份档案；返回它的 id */
        suspend fun add(profile: AiProviderProfile): String {
            mutate { it + profile }
            return profile.id
        }

        /** 更新一份档案（按 id） */
        suspend fun update(profile: AiProviderProfile) {
            mutate { list ->
                val index = list.indexOfFirst { it.id == profile.id }
                if (index >= 0) list.toMutableList().also { it[index] = profile } else list
            }
        }

        /** 删掉一份档案 */
        suspend fun delete(id: String) {
            // 整份删除时顺手清掉指向它的「当前使用」指针：
            // 留着悬空指针会让后续新建的插件档案误以为已经有活动档案（loadActiveId 非空），
            // 从而不被设为当前，界面也显示不出「使用中」。
            dataStore.edit { prefs ->
                val current = decodeProfiles(prefs[KEY_PROFILES])
                val next = current.filterNot { it.id == id }
                if (next.isEmpty()) {
                    prefs.remove(KEY_PROFILES)
                } else {
                    prefs[KEY_PROFILES] = AiProviderCodec.encode(next)
                }
                if (prefs[KEY_ACTIVE_ID] == id) prefs.remove(KEY_ACTIVE_ID)
            }
        }

        /**
         * 设定当前生效的档案。
         *
         * 指向一份**停用**或**不完整**的档案时拒绝 ——
         * 指针的唯一作用是「告诉调用方该用哪份」，
         * 指错了的表现是聊天时突然用不了，而用户没做过任何操作。
         *
         * 校验与写指针在**同一个事务**里：分两步的话，两步之间目标被删除或停用时，
         * 指针会落到一份不存在/不可用的档案上，只能靠读取侧的回退兜底 ——
         * 那会让「当前用哪份」在界面上短暂显示错的东西。
         */
        suspend fun setActive(id: String): Boolean {
            var accepted = false
            dataStore.edit { prefs ->
                val target = decodeProfiles(prefs[KEY_PROFILES]).firstOrNull { it.id == id }
                if (target != null && target.enabled && target.isComplete) {
                    prefs[KEY_ACTIVE_ID] = id
                    accepted = true
                }
            }
            return accepted
        }

        /** 清掉「当前使用」指针（没有档案可指时用） */
        suspend fun setActiveId(id: String?) {
            dataStore.edit { prefs ->
                if (id.isNullOrBlank()) {
                    prefs.remove(KEY_ACTIVE_ID)
                } else {
                    prefs[KEY_ACTIVE_ID] = id
                }
            }
        }

        companion object {
            private val KEY_PROFILES = stringPreferencesKey("profiles")
            private val KEY_ACTIVE_ID = stringPreferencesKey("active_id")

            /** 从偏好里解出档案列表；[profiles] 流与 [mutate] 事务共用同一套规则 */
            private fun decodeProfiles(raw: String?): List<AiProviderProfile> {
                if (raw.isNullOrBlank()) return emptyList()
                return runCatching { AiProviderCodec.decode(raw) }.getOrElse { emptyList() }
            }
        }
    }
