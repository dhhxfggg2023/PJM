package com.dhhxfggg.pjm.domain.ai.search

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 可用的联网搜索服务。
 *
 * ### 为什么只有两家
 * 搜索服务本身很多（SerpApi、博查、百度、Brave、Firecrawl、Exa、AnySearch…），
 * 但它们对我们的**用处不一样**：AI 要能「查完再读那篇网页」，
 * 就必须有一家同时提供「搜索」和「按 URL 取正文」两个能力。
 *
 * 只提供搜索的那几家，回答里只能带标题和摘要 —— 用户说「总结这个链接」时
 * 无能为力。所以先只接同时具备两种能力的两家，其余等真有需求再加 ——
 * 加一个没有正文提取的提供商，等于把一个做不全的能力摆到用户面前。
 *
 * @property id 稳定标识（落库用，不要改）
 * @property title 界面显示名
 * @property needsKey 是否需要 API Key
 * @property keyUrl 去哪申请 Key
 */
enum class SearchProvider(
    val id: String,
    val title: String,
    val needsKey: Boolean,
    val keyUrl: String,
) {
    /**
     * DeepSeek 官方搜索。
     *
     * 用**对话服务同一个 Key**，用户不需要再单独申请一份 ——
     * 这是它相对其他服务的最大优势。
     */
    DEEPSEEK(
        id = "deepseek",
        title = "DeepSeek 官方搜索",
        // 不再要求单独填 Key：同一个平台的搜索与对话共用一个 Key，
        // 由 [SearchAccessResolver] 从当前对话档案里取（见它的注释）。
        // 旧配置里单独填过的 Key 仍然有效，优先级更高。
        needsKey = false,
        keyUrl = "https://platform.deepseek.com/api_keys",
    ),

    /**
     * Tavily：专为 AI 设计的搜索 API，搜索与正文提取都很稳。
     *
     * Key 与对话模型的 Key 是**两回事**（不同平台的账号），界面上要写清楚，
     * 否则用户会把对话 Key 填进来，然后一直 401。
     */
    TAVILY(
        id = "tavily",
        title = "Tavily",
        needsKey = true,
        keyUrl = "https://app.tavily.com/home",
    ),
    ;

    companion object {
        /** 按 id 找；认不出时返回 null（老数据里可能有已下线服务） */
        fun byId(id: String?): SearchProvider? = entries.firstOrNull { it.id == id }
    }
}

private val Context.aiSearchDataStore by contextScopedDataStore(
    name = "ai_search",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 联网搜索的配置：用哪家、Key 是什么、开没开。
 *
 * ### 为什么 Key 单独存
 * Tavily 完全是另一个平台，它的 Key 不属于任何模型服务档案。
 * DeepSeek 不需要这一份：搜索与对话共用同一个 Key，
 * 由 [SearchAccessResolver] 从当前对话档案里解析（旧配置里单独填过的仍然优先）。
 *
 * ### 加密
 * 与对话 Key 一样走 AndroidKeyStore AES-GCM（见 [SearchCredentialCipher]）。
 * 旧版本写下的**明文**没有 `v1:` 前缀：读出时原样使用，下一次保存或
 * [load] 时自动升级成密文。密钥库不可用时**不落明文**，与对话 Key / 解压密码的
 * 「不可用就停用」口径一致。
 */
@Singleton
class SearchSettingsStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiSearchDataStore

        /** 当前配置 */
        val settings: Flow<SearchSettings> =
            dataStore.data.map { prefs ->
                SearchSettings(
                    enabled = prefs[KEY_ENABLED] ?: false,
                    providerId = prefs[KEY_PROVIDER_ID],
                    apiKey = decodeKey(prefs[KEY_API_KEY]),
                )
            }

        /** 读一次。顺手把旧版明文升级成密文（幂等）。 */
        suspend fun load(): SearchSettings {
            migrateLegacyKey()
            return settings.first()
        }

        /** 存储值 → 明文；密文解不开时按「没有 Key」处理，不把密文当成 Key 发出去 */
        private fun decodeKey(stored: String?): String? {
            if (stored.isNullOrBlank()) return null
            if (!SearchCredentialCipher.looksSealed(stored)) return stored
            return SearchCredentialCipher.open(stored)
        }

        /**
         * 旧版明文 → 密文。
         *
         * 读的时候已经能兼容明文，为什么还要主动迁移：用户升级后可能**再也不保存**
         * 搜索配置，明文就会一直躺在磁盘上。
         */
        private suspend fun migrateLegacyKey() {
            dataStore.edit { prefs ->
                val raw = prefs[KEY_API_KEY] ?: return@edit
                if (SearchCredentialCipher.looksSealed(raw)) return@edit
                val sealed = SearchCredentialCipher.seal(raw)
                if (sealed == null) {
                    PjmLogger.w(TAG, "密钥库不可用，拒绝保留明文搜索 Key")
                    prefs.remove(KEY_API_KEY)
                } else {
                    prefs[KEY_API_KEY] = sealed
                }
            }
        }

        /** 整份保存 */
        suspend fun save(next: SearchSettings) {
            dataStore.edit { prefs ->
                prefs[KEY_ENABLED] = next.enabled
                if (next.providerId.isNullOrBlank()) {
                    prefs.remove(KEY_PROVIDER_ID)
                } else {
                    prefs[KEY_PROVIDER_ID] = next.providerId
                }
                if (next.apiKey.isNullOrBlank()) {
                    prefs.remove(KEY_API_KEY)
                } else {
                    val sealed = SearchCredentialCipher.seal(next.apiKey)
                    if (sealed == null) {
                        // 密钥库不可用：宁可不存，也不能把第三方账号凭据明文落盘。
                        PjmLogger.w(TAG, "密钥库不可用，拒绝明文保存搜索 Key")
                        prefs.remove(KEY_API_KEY)
                    } else {
                        prefs[KEY_API_KEY] = sealed
                    }
                }
            }
        }

        companion object {
            private const val TAG = "SearchSettingsStore"
            private val KEY_ENABLED = booleanPreferencesKey("enabled")
            private val KEY_PROVIDER_ID = stringPreferencesKey("provider_id")
            private val KEY_API_KEY = stringPreferencesKey("api_key")
        }
    }

/**
 * 搜索配置快照。
 *
 * @property enabled 用户是否开了联网搜索
 * @property providerId 用哪家；null = 还没选
 * @property apiKey 该家的 Key（读取时已解密）；DeepSeek 可以为空（复用对话服务的 Key）
 */
data class SearchSettings(
    val enabled: Boolean = false,
    val providerId: String? = null,
    val apiKey: String? = null,
) {
    /** 当前选中的服务 */
    val provider: SearchProvider? get() = SearchProvider.byId(providerId)

    /**
     * 能不能真的搜。
     *
     * 三个条件缺一不可：开了、选了服务、Key 有值。
     * 单独一个 `enabled` 不能让工具出现在清单里 —— 那会让模型调用一个
     * 必然失败的工具，用户看到的是「AI 说它搜了，但什么都没查到」。
     */
    val isUsable: Boolean
        get() {
            val p = provider ?: return false
            return enabled && (!p.needsKey || !apiKey.isNullOrBlank())
        }
}
