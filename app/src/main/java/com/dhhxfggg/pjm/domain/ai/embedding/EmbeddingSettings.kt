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
 * @property providerId 用哪份服务档案；null = 没选
 * @property modelId 用哪个向量模型；null = 没选
 */
data class EmbeddingSettings(
    val enabled: Boolean = false,
    val providerId: String? = null,
    val modelId: String? = null,
) {
    val ready: Boolean
        get() = enabled && !providerId.isNullOrBlank() && !modelId.isNullOrBlank()

    /** 向量缓存按「档案 + 模型」隔离：换了模型，旧向量不能再比 */
    val key: String
        get() = (providerId ?: "") + "|" + (modelId ?: "")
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
                    providerId = prefs[KEY_PROVIDER]?.takeIf { it.isNotBlank() },
                    modelId = prefs[KEY_MODEL]?.takeIf { it.isNotBlank() },
                )
            }

        suspend fun load(): EmbeddingSettings = settings.first()

        /** 整份写回：开关与模型必须同时生效，不能出现「开了但还在用旧模型」 */
        suspend fun save(next: EmbeddingSettings) {
            dataStore.edit { prefs ->
                prefs[KEY_ENABLED] = next.enabled
                if (next.providerId.isNullOrBlank()) {
                    prefs.remove(KEY_PROVIDER)
                } else {
                    prefs[KEY_PROVIDER] = next.providerId
                }
                if (next.modelId.isNullOrBlank()) {
                    prefs.remove(KEY_MODEL)
                } else {
                    prefs[KEY_MODEL] = next.modelId
                }
            }
        }

        private companion object {
            val KEY_ENABLED = booleanPreferencesKey("enabled")
            val KEY_PROVIDER = stringPreferencesKey("provider")
            val KEY_MODEL = stringPreferencesKey("model")
        }
    }

private val Context.aiEmbeddingDataStore by contextScopedDataStore(
    name = "ai_embedding",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
