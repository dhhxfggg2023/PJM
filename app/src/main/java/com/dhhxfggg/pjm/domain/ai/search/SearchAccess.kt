package com.dhhxfggg.pjm.domain.ai.search

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 「联网搜索到底能不能用、用哪个 Key」的唯一判定（纯逻辑，不碰 Keystore）。
 *
 * @param settings 当前搜索配置
 * @param activeProfile 当前对话档案（只有 DeepSeek 无专用 Key 时才需要）
 * @param loadProfileKey 读取某份对话档案的 Key（生产实现走 Keystore，测试传内存值）
 * @return 可用的访问凭据；不满足条件返回 null
 */
internal fun resolveFrom(
    settings: SearchSettings,
    activeProfile: AiProviderProfile?,
    loadProfileKey: (String) -> String?,
): SearchAccess? {
    if (!settings.enabled) return null
    val provider = settings.provider ?: return null
    if (settings.missing != null) return null
    val dedicated = settings.apiKey?.takeIf { it.isNotBlank() }
    return when (provider) {
        SearchProvider.DEEPSEEK -> {
            if (dedicated != null) {
                SearchAccess(SearchProvider.DEEPSEEK, dedicated)
            } else {
                val profile = activeProfile ?: return null
                val base = profile.baseUrl.trim().trimEnd('/')
                if (!isOfficialDeepSeekHost(base)) return null
                val key = loadProfileKey(profile.id)?.takeIf { it.isNotBlank() } ?: return null
                SearchAccess(SearchProvider.DEEPSEEK, key, base)
            }
        }
        SearchProvider.SEARXNG ->
            SearchAccess(
                SearchProvider.SEARXNG,
                dedicated.orEmpty(),
                endpoint = normalizeSearxngEndpoint(settings.endpoint.orEmpty()),
            )
        SearchProvider.CUSTOM ->
            SearchAccess(
                SearchProvider.CUSTOM,
                dedicated.orEmpty(),
                endpoint = settings.endpoint.orEmpty().trim(),
                custom = settings.custom,
            )
        else -> SearchAccess(provider, dedicated.orEmpty())
    }
}

/** SEARXNG 实例地址归一化（:app 侧入口，逻辑与 :core:domain 同名纯函数一致） */
internal fun normalizeSearxngEndpoint(endpoint: String): String = endpoint.trim().trimEnd('/')

/** 把对话服务的 baseUrl 拼成 DeepSeek 的搜索接口地址（逻辑与 :core:domain 同名纯函数一致） */
internal fun deepSeekEndpoint(
    baseUrl: String,
    path: String,
): String {
    val root =
        baseUrl
            .trim()
            .trimEnd('/')
            .removeSuffix("/chat/completions")
    return root + "/" + path.trimStart('/')
}

/** 是否官方 DeepSeek 端点。必须按解析后的主机名精确判断。 */
internal fun isOfficialDeepSeekHost(baseUrl: String): Boolean {
    val base = baseUrl.trim().trimEnd('/')
    val host = base.toHttpUrlOrNull()?.host?.lowercase() ?: return false
    return host == "api.deepseek.com" || host.endsWith(".api.deepseek.com")
}

/**
 * 联网搜索凭据解析器：唯一回答「现在能不能搜、用哪份 Key 与地址」。
 */
@Singleton
class SearchAccessResolver
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val settingsStore: SearchSettingsStore,
        private val providerStore: AiProviderStore,
    ) {
        suspend fun resolve(): SearchAccess? =
            withContext(Dispatchers.IO) {
                val settings = settingsStore.load()
                val provider = settings.provider
                val active = if (provider == SearchProvider.DEEPSEEK && settings.apiKey.isNullOrBlank()) providerStore.loadActive() else null
                resolveFrom(settings, active) { id -> AiCredentialStore.loadForProfile(context, id) }
            }
    }
