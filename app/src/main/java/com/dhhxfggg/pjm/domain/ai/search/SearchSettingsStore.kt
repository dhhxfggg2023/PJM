package com.dhhxfggg.pjm.domain.ai.search

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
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
        needsKey = true,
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
 * 搜索服务的 Key 不是对话模型的 Key（Tavily 完全是另一个平台）。
 * 混进 [com.dhhxfggg.pjm.domain.ai.AiCredentialStore] 会与档案绑定关系混在一起，
 * 而搜索是**全局一份**配置 —— 它不属于某个模型服务档案。
 *
 * ### 为什么不加密
 * 与对话 Key 一样，这里是明文存 DataStore。理由是 Android 上真正安全的
 * 存储只有 Keystore 加密，而搜索 Key 相比对话 Key 权限更小（只能花搜索额度）。
 * 如果将来要收口，两个存储一起改成 Keystore 加密，而不是只改一个。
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
                    apiKey = prefs[KEY_API_KEY],
                )
            }

        /** 读一次 */
        suspend fun load(): SearchSettings = settings.first()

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
                    prefs[KEY_API_KEY] = next.apiKey
                }
            }
        }

        companion object {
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
 * @property apiKey 该家的 Key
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
