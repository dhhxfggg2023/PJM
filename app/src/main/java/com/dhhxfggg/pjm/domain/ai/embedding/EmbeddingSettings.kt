package com.dhhxfggg.pjm.domain.ai.embedding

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
 * 语义检索（embedding）的配置。
 *
 * ### 为什么默认关、且必须手动选模型
 * 打开之后，记忆与知识库的原文会被发送给你选的 embedding 服务；
 * 每次提问也会多发一次很小的请求。这不是「装完就能悄悄用」的功能。
 *
 * @property enabled 总开关（默认关）
 * @property baseUrl 向量服务地址（OpenAI 兼容，通常以 /v1 结尾）；空 = 没配
 * @property modelId 向量模型名；空 = 没配
 *
 * ### 为什么不再复用对话模型的服务档案
 * 向量服务和对话服务是两家、两套凭据、两个模型。DeepSeek 这类只提供对话的服务
 * 根本没有 /embeddings；让用户先去「对话模型」里建一份档案再回来选，既绕路，
 * 也会把「聊天 Key」和「向量 Key」混成一份。这里自带地址、模型与独立的 Key 槽位。
 */
data class EmbeddingSettings(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val modelId: String = "",
) {
    val ready: Boolean
        get() = enabled && baseUrl.isNotBlank() && modelId.isNotBlank()

    /** 向量缓存按「服务地址 + 模型」隔离：换了服务或模型，旧向量不能再比 */
    val key: String
        get() = baseUrl.trimEnd('/') + "|" + modelId
}

@Singleton
class EmbeddingSettingsStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiEmbeddingDataStore

        val settings: Flow<EmbeddingSettings> =
            dataStore.data.map { prefs ->
                EmbeddingSettings(
                    enabled = prefs[KEY_ENABLED] ?: false,
                    baseUrl = prefs[KEY_BASE_URL].orEmpty(),
                    modelId = prefs[KEY_MODEL].orEmpty(),
                )
            }

        suspend fun load(): EmbeddingSettings = settings.first()

        /** 整份写回：开关与模型必须同时生效，不能出现「开了但还在用旧模型」 */
        suspend fun save(next: EmbeddingSettings) {
            dataStore.edit { prefs ->
                prefs[KEY_ENABLED] = next.enabled
                if (next.baseUrl.isBlank()) {
                    prefs.remove(KEY_BASE_URL)
                } else {
                    prefs[KEY_BASE_URL] = next.baseUrl.trim().trimEnd('/')
                }
                if (next.modelId.isBlank()) {
                    prefs.remove(KEY_MODEL)
                } else {
                    prefs[KEY_MODEL] = next.modelId.trim()
                }
            }
        }

        private companion object {
            val KEY_ENABLED = booleanPreferencesKey("enabled")
            val KEY_BASE_URL = stringPreferencesKey("base_url")
            val KEY_MODEL = stringPreferencesKey("model")
        }
    }

private val Context.aiEmbeddingDataStore by contextScopedDataStore(
    name = "ai_embedding",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
