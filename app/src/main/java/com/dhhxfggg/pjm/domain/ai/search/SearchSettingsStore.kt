package com.dhhxfggg.pjm.domain.ai.search

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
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

private val Context.aiSearchDataStore by contextScopedDataStore(
    name = "ai_search",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 联网搜索配置的持久化：用哪家、Key、地址、自定义协议、开没开。
 *
 * ### 为什么 Key 单独存、并加密
 * 搜索平台与对话模型平台不一定相同，Key 不属于任何模型档案；旧版本单独填过的 DeepSeek Key
 * 也仍然有效，优先级更高。Key 与对话 Key 一样走 AndroidKeyStore AES-GCM（见 [SearchCredentialCipher]），
 * 整条只加密一个值（保持旧数据可读）。旧版明文没有 `v1:` 前缀：读出时原样使用，
 * 下一次保存或 [load] 时自动升级成密文；密钥库不可用时不落明文。
 *
 * ### 非敏感字段
 * 地址、鉴权方式、请求方法、请求体模板与字段路径都是普通配置，按独立 key 明文存；
 * 空值 / 默认值直接移除，读回时恢复默认（老 DataStore 没有这些 key，自然兼容）。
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
                    endpoint = prefs[KEY_ENDPOINT]?.takeIf { it.isNotBlank() },
                    custom =
                        CustomSearchConfig(
                            auth = enumOr(prefs[KEY_CUSTOM_AUTH], CustomAuth.BEARER),
                            method = enumOr(prefs[KEY_CUSTOM_METHOD], CustomMethod.POST),
                            bodyTemplate = prefs[KEY_CUSTOM_BODY]?.takeIf { it.isNotBlank() } ?: CustomSearchConfig.DEFAULT_BODY_TEMPLATE,
                            resultsPath = prefs[KEY_CUSTOM_RESULTS_PATH] ?: CustomSearchConfig.DEFAULT_RESULTS_PATH,
                            titlePath = prefs[KEY_CUSTOM_TITLE_PATH] ?: CustomSearchConfig.DEFAULT_TITLE_PATH,
                            urlPath = prefs[KEY_CUSTOM_URL_PATH] ?: CustomSearchConfig.DEFAULT_URL_PATH,
                            snippetPath = prefs[KEY_CUSTOM_SNIPPET_PATH] ?: CustomSearchConfig.DEFAULT_SNIPPET_PATH,
                        ),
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
                prefs.putOrRemove(KEY_PROVIDER_ID, next.providerId?.takeIf { it.isNotBlank() })
                prefs.putOrRemove(KEY_ENDPOINT, next.endpoint?.trim()?.takeIf { it.isNotEmpty() })
                saveCustom(prefs, next.custom)
                val rawKey = next.apiKey?.takeIf { it.isNotBlank() }
                if (rawKey == null) {
                    prefs.remove(KEY_API_KEY)
                } else {
                    val sealed = SearchCredentialCipher.seal(rawKey)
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

        /** 自定义协议：只落非默认、非空的值 */
        private fun saveCustom(
            prefs: MutablePreferences,
            custom: CustomSearchConfig,
        ) {
            prefs.putOrRemove(KEY_CUSTOM_AUTH, custom.auth.takeIf { it != CustomAuth.BEARER }?.name)
            prefs.putOrRemove(KEY_CUSTOM_METHOD, custom.method.takeIf { it != CustomMethod.POST }?.name)
            val body = custom.bodyTemplate.trim()
            prefs.putOrRemove(
                KEY_CUSTOM_BODY,
                body.takeIf { it.isNotEmpty() && it != CustomSearchConfig.DEFAULT_BODY_TEMPLATE },
            )
            prefs.putOrRemove(KEY_CUSTOM_RESULTS_PATH, custom.resultsPath.trim().takeIf { it.isNotEmpty() && it != CustomSearchConfig.DEFAULT_RESULTS_PATH })
            prefs.putOrRemove(KEY_CUSTOM_TITLE_PATH, custom.titlePath.trim().takeIf { it.isNotEmpty() && it != CustomSearchConfig.DEFAULT_TITLE_PATH })
            prefs.putOrRemove(KEY_CUSTOM_URL_PATH, custom.urlPath.trim().takeIf { it.isNotEmpty() && it != CustomSearchConfig.DEFAULT_URL_PATH })
            prefs.putOrRemove(KEY_CUSTOM_SNIPPET_PATH, custom.snippetPath.trim().takeIf { it.isNotEmpty() && it != CustomSearchConfig.DEFAULT_SNIPPET_PATH })
        }

        private fun MutablePreferences.putOrRemove(
            key: androidx.datastore.preferences.core.Preferences.Key<String>,
            value: String?,
        ) {
            if (value == null) {
                remove(key)
            } else {
                this[key] = value
            }
        }

        private inline fun <reified T : Enum<T>> enumOr(
            stored: String?,
            default: T,
        ): T = enumValues<T>().firstOrNull { it.name == stored } ?: default

        companion object {
            private const val TAG = "SearchSettingsStore"
            private val KEY_ENABLED = booleanPreferencesKey("enabled")
            private val KEY_PROVIDER_ID = stringPreferencesKey("provider_id")
            private val KEY_API_KEY = stringPreferencesKey("api_key")
            private val KEY_ENDPOINT = stringPreferencesKey("endpoint")
            private val KEY_CUSTOM_AUTH = stringPreferencesKey("custom_auth")
            private val KEY_CUSTOM_METHOD = stringPreferencesKey("custom_method")
            private val KEY_CUSTOM_BODY = stringPreferencesKey("custom_body")
            private val KEY_CUSTOM_RESULTS_PATH = stringPreferencesKey("custom_results_path")
            private val KEY_CUSTOM_TITLE_PATH = stringPreferencesKey("custom_title_path")
            private val KEY_CUSTOM_URL_PATH = stringPreferencesKey("custom_url_path")
            private val KEY_CUSTOM_SNIPPET_PATH = stringPreferencesKey("custom_snippet_path")
        }
    }
